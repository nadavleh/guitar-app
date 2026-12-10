// Area "feedback": haptics + motion spec (GUI_DESIGN.md §5). Pins src/theory/feedbackSpec.ts
// against the Kotlin twin (theory/src/test/.../FeedbackSpecTest.kt). Run alone:
//   npm run verify -- feedback

import { readFileSync } from "node:fs";
import { check } from "./harness";
import { MotionSpec, InTuneEdge, VerdictEdge } from "../../src/theory/feedbackSpec";

export function run(): void {
  check("motion constants match the design table",
    MotionSpec.ANSWER_PULSE_MS === 180 && MotionSpec.ANSWER_PULSE_SCALE === 1.04 &&
    MotionSpec.ANSWER_SHAKE_MS === 240 && MotionSpec.ANSWER_SHAKE_CYCLES === 3 && MotionSpec.ANSWER_SHAKE_DP === 4 &&
    MotionSpec.CELL_POP_MS === 90 && MotionSpec.CELL_POP_FROM === 0.85 && MotionSpec.PROGRESS_TWEEN_MS === 300 &&
    MotionSpec.SELECTION_TWEEN_MS === 100 && MotionSpec.REVEAL_FADE_MS === 160);

  check("reduced motion: switch or OS scale 0",
    !MotionSpec.reduced(false, 1) && MotionSpec.reduced(true, 1) && MotionSpec.reduced(false, 0) && !MotionSpec.reduced(false, 0.5));

  check("shake rests at both ends", Math.abs(MotionSpec.shakeOffset(0)) < 1e-9 && Math.abs(MotionSpec.shakeOffset(1)) < 1e-9);
  let max = 0;
  for (let i = 1; i <= 1000; i++) max = Math.max(max, Math.abs(MotionSpec.shakeOffset(i / 1000)));
  check(`shake amplitude within 4 (${max.toFixed(2)})`, max <= 4 && max > 2);
  check("pulse peaks at 1.04 halfway",
    Math.abs(MotionSpec.pulseScale(0) - 1) < 1e-9 && Math.abs(MotionSpec.pulseScale(0.5) - 1.04) < 1e-9);

  {
    const e = new InTuneEdge();
    const seq: [number | null, boolean][] = [
      [null, false], [20, false], [4, true], [-3, false], [6.5, false], [4.9, false],
      [12, false], [-5, true], [null, false], [0, true],
    ];
    check("tuner confirms once per entry with hysteresis", seq.every(([c, want]) => e.update(c) === want));
  }

  {
    const v = new VerdictEdge();
    const ok = v.update([null, null, null, null]) === null &&
      v.update([true, null, null, null]) === "Confirm" &&
      v.update([true, null, null, null]) === null &&
      v.update([true, false, true, null]) === "Reject" &&
      v.update([null, null, null, null]) === null &&
      v.update([true, true, true, true]) === "Confirm" &&
      new VerdictEdge().update([false]) === "Reject";
    check("verdict edge fires once per newly judged answer", ok);
  }

  // Settings persisted + exported, and the helper is the only vibrate caller.
  {
    const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), "utf8");
    const app = read("../src/app/appState.ts");
    for (const k of ["haptics", "reduceMotion"]) {
      check(`appState persists + exports ${k}`, app.includes(`${k}: this.${k}`) && app.includes(`${k}: bool(`));
    }
    const fx = read("../src/app/fx.ts");
    check("fx.ts honours prefers-reduced-motion", fx.includes("prefers-reduced-motion"));
    check("fx.ts gates navigator.vibrate", fx.includes("navigator.vibrate"));
    const css = read("../src/style.css");
    check("style.css turns animations off under reduce-motion",
      css.includes(".reduce-motion") && css.includes("prefers-reduced-motion"));
  }
}
