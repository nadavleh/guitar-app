// Area "version" of the web parity checks (split out of the old monolithic verify.ts).
// Run alone: npm run verify -- version

import { readFileSync } from "node:fs";
import { check } from "./harness";

export function run(): void {

  // --- Version numbers must not drift ---
  // package.json had silently fallen 33 minor versions behind APP_VERSION (2.38.9 vs
  // 2.71.3) despite the "keep in sync" comment on the constant. Read the file rather than
  // importing it: resolveJsonModule is off in tsconfig, and verify runs under Node.
  {
    const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), "utf8");
    const pkgVersion = (JSON.parse(read("../package.json")) as { version: string }).version;
    // Read appState.ts as TEXT rather than importing it: this script runs under plain Node,
    // and importing the app-state module would execute its browser-facing module scope.
    const appVersion = /APP_VERSION\s*=\s*"([^"]+)"/.exec(read("../src/app/appState.ts"))?.[1];
    check(`package.json ${pkgVersion} === APP_VERSION ${appVersion}`, !!appVersion && pkgVersion === appVersion);
  }

  // --- Shared app bar (GUI_DESIGN.md §3.2): no hand-built headers, no per-screen Back ---
  // Every tool screen draws its header with dom.ts appBar(); browser Back / Escape and the
  // tab bar own navigation. Kotlin twin: theory/src/jvmTest/.../AppBarLintTest.kt.
  {
    const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), "utf8");
    const screens = [
      "cavaqProgUI.ts", "decomposeUI.ts", "earTrainingUI.ts", "metronomeUI.ts", "rhythmUnitsUI.ts",
      "sambaLooperUI.ts", "cagedTrainerUI.ts", "songsUI.ts", "theoryUI.ts", "loopUI.ts", "ui.ts",
    ];
    for (const f of screens) {
      const src = read(`../src/app/${f}`);
      check(`${f}: uses appBar()`, src.includes("appBar({"));
      check(`${f}: no per-screen Back button`, !src.includes('btn("Back"'));
      check(`${f}: no hand-built tool-title/tool-topbar header`,
        !src.includes('class: "tool-title"') && !src.includes('class: "tool-topbar"'));
    }
  }

  // --- Component consolidation (GUI_DESIGN.md §4): shared pieces, no typed glyph labels ---
  // Kotlin twin (fuller scan, both platforms): theory/src/test/.../ComponentLintTest.kt.
  {
    const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), "utf8");
    const dom = read("../src/app/dom.ts");
    for (const fn of ["segmented<", "choiceGrid<", "checkChip(", "switchRow(", "iconTextButton(", "prevButton(",
      "nextButton(", "playStopButton(", "pickerButton(", "stepButton("]) {
      check(`dom.ts exports ${fn.replace(/[<(]$/, "")}()`, dom.includes(`export function ${fn}`));
    }
    // Every screen is scanned, Drums (sambaLooperUI.ts) included since its consolidation pass.
    const typed = /(?<![\w.])(?:btn|chip|checkChip|iconTextButton|prevButton|nextButton)\(\s*"[^"]*(?:◀|▶|‹|›|▾|▲|▼|■|♪|⚙|✔|✘|✓|✗|↻|↶|✎|✕)/;
    for (const f of ["cavaqProgUI.ts", "decomposeUI.ts", "earTrainingUI.ts", "metronomeUI.ts", "rhythmUnitsUI.ts",
      "cagedTrainerUI.ts", "songsUI.ts", "theoryUI.ts", "loopUI.ts", "ui.ts", "transport.ts", "sambaLooperUI.ts"]) {
      const hit = typed.exec(read(`../src/app/${f}`));
      check(`${f}: no typed glyph / emoji in a button label${hit ? ` (${hit[0]})` : ""}`, hit === null);
    }
  }
}
