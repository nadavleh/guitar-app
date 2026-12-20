/// <reference types="vite/client" />
// Runtime sanity checks for the ported theory + audio engines. Built as an SSR
// bundle (`vite build --ssr`) and run under Node, so we exercise the real modules
// the browser uses. Pins the TS ports against the Kotlin ones.
//
// The checks live in test/verify/<area>.ts. No args runs every area:
//   npm run verify
// Names run only those areas (the build still bundles everything):
//   npm run verify -- cavaq chords
// Exit code is non-zero on any failed check, an unknown area, or a crashed area.

import { stats } from "./verify/harness";
// Areas are discovered, not listed: every test/verify/<area>.ts exporting `run` is an area
// (harness.ts has none). Parallel branches adding areas therefore never conflict here.
// An area's run() may be async (e.g. a state class driven on fake timers): it is awaited.
const MODULES = import.meta.glob<{ run?: () => void | Promise<void> }>("./verify/*.ts", { eager: true });
const AREAS: Record<string, () => void | Promise<void>> = {};
for (const [path, mod] of Object.entries(MODULES).sort(([a], [b]) => a.localeCompare(b))) {
  const name = path.replace(/^.*\/(.*)\.ts$/, "$1");
  if (typeof mod.run === "function") AREAS[name] = mod.run;
}
if (Object.keys(AREAS).length < 10) {
  console.error(`area discovery found only: ${Object.keys(AREAS).join(", ")}`);
  process.exit(2);
}

const requested = process.argv.slice(2).filter((a) => !a.startsWith("-"));
const unknown = requested.filter((a) => !(a in AREAS));
if (unknown.length > 0) {
  console.error(`unknown area(s): ${unknown.join(", ")}\navailable: ${Object.keys(AREAS).join(", ")}`);
  process.exit(2);
}

async function main(): Promise<void> {
  for (const name of requested.length > 0 ? requested : Object.keys(AREAS)) {
    stats.area = name;
    try {
      await AREAS[name]();
    } catch (e) {
      stats.failed++;
      console.error(`  ✗ [${name}] area crashed: ${e instanceof Error ? (e.stack ?? e.message) : String(e)}`);
    }
  }
  console.log(`\n${stats.passed} passed, ${stats.failed} failed`);
  process.exit(stats.failed === 0 ? 0 : 1);
}
void main();
