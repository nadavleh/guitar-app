// Area "nav": URL-hash routes behind the browser Back button and deep links
// (src/app/route.ts, GUI_DESIGN.md §3.3). Run alone: npm run verify -- nav

import { readFileSync } from "node:fs";
import { check } from "./harness";
import { HOME_SLUG, parseRouteHash, routeHash } from "../../src/app/route";

/** The string values of `export enum <name> { A = "A", … }` in a source file, read as
 *  TEXT (importing appState/earTrainingState would run browser-facing module scope). */
function enumValues(rel: string, name: string): string[] {
  const src = readFileSync(new URL(rel, import.meta.url), "utf8");
  const body = new RegExp(`export enum ${name} \\{([^}]*)\\}`).exec(src)?.[1] ?? "";
  return [...body.matchAll(/=\s*"([^"]+)"/g)].map((m) => m[1]);
}

export function run(): void {
  const sheets = enumValues("../src/app/appState.ts", "Sheet");
  const subs = enumValues("../src/app/earTrainingState.ts", "EarSubMode");
  check(`found the Sheet enum (${sheets.length} values)`, sheets.length >= 13);
  check(`found the EarSubMode enum (${subs.length} values)`, subs.length >= 8);

  // Home.
  check("home writes #neck", routeHash(null, "Progression") === HOME_SLUG);
  const home = parseRouteHash("#neck");
  check("#neck parses to home", home !== null && home.sheet === null);
  check("empty hash = no route (keep the restored screen)", parseRouteHash("") === null && parseRouteHash("#") === null);
  check("unknown hash = no route", parseRouteHash("#nope") === null);

  // Every sheet round-trips, gets a lowercase slug, and no two sheets share one.
  const seen = new Set<string>();
  for (const s of sheets) {
    const h = routeHash(s, "Progression");
    const head = h.split("/")[0];
    check(`${s} has its own lowercase slug (${head})`, head === head.toLowerCase() && head !== s && !seen.has(head));
    seen.add(head);
    const p = parseRouteHash("#" + h);
    check(`#${h} round-trips to ${s}`, p !== null && p.sheet === s);
    // Old links used the bare enum name.
    const legacy = parseRouteHash("#" + s);
    check(`legacy #${s} still deep-links`, legacy !== null && legacy.sheet === s);
  }

  // Ear sub-modes ride in the second segment.
  check("ear progressions hash", routeHash("EarTraining", "Progression") === "ear/progressions");
  for (const sub of subs) {
    const h = routeHash("EarTraining", sub);
    check(`ear sub ${sub} has a slug (${h})`, h.startsWith("ear/") && h.length > 4);
    const p = parseRouteHash("#" + h);
    check(`#${h} round-trips to Ear/${sub}`, p !== null && p.sheet === "EarTraining" && p.earSub === sub);
  }
  const bareEar = parseRouteHash("#ear");
  check("#ear alone keeps the current sub-mode", bareEar !== null && bareEar.sheet === "EarTraining" && bareEar.earSub === null);
  check("sub-mode segment is ignored off Ear", parseRouteHash("#drums/progressions")?.earSub === null);
}
