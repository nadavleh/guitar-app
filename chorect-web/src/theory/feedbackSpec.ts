// The feedback vocabulary (GUI_DESIGN.md §5, GUI review §4.3 / §4.5) as pure data and
// logic. Kotlin twin: theory/src/main/kotlin/app/guitar/theory/FeedbackSpec.kt.
//
// Haptics are fired ONLY from user-input handlers (a tap, a long-press, an answer, a tuner
// reading crossing into tune) — never from a sequencer / beat callback: the vibration
// motor is audible and would fight the click while a loop plays.

/** Tick: step cell / chip / segmented. Confirm: correct answer, tuner in tune.
 *  Reject: wrong answer, destructive commit. LongPress: a long-press was recognised. */
export type HapticKind = "Tick" | "Confirm" | "Reject" | "LongPress";

const SHAKE_CYCLES = 3;
const SHAKE_DP = 4;
const PULSE_SCALE = 1.04;

/** Motion constants and the shared easing maths (Kotlin MotionSpec). */
export const MotionSpec = {
  ANSWER_PULSE_MS: 180,
  ANSWER_PULSE_SCALE: PULSE_SCALE,
  ANSWER_SHAKE_MS: 240,
  ANSWER_SHAKE_CYCLES: SHAKE_CYCLES,
  ANSWER_SHAKE_DP: SHAKE_DP,
  CELL_POP_MS: 90,
  CELL_POP_FROM: 0.85,
  PROGRESS_TWEEN_MS: 300,
  SELECTION_TWEEN_MS: 100,
  REVEAL_FADE_MS: 160,

  /** Motion is off when the app's "Reduce motion" switch is on, or the OS animator
   *  scale is 0 (web: prefers-reduced-motion maps to scale 0). */
  reduced(setting: boolean, osAnimatorScale: number): boolean {
    return setting || osAnimatorScale === 0;
  },

  /** Horizontal shake offset (dp/px) at progress t in 0..1: 3 decaying sine cycles. */
  shakeOffset(t: number): number {
    const c = Math.min(Math.max(t, 0), 1);
    return Math.sin(2 * Math.PI * SHAKE_CYCLES * c) * SHAKE_DP * (1 - c);
  },

  /** Correct-answer pulse scale at progress t: 1 → 1.04 at t = 0.5 → 1. */
  pulseScale(t: number): number {
    const c = Math.min(Math.max(t, 0), 1);
    return 1 + (PULSE_SCALE - 1) * Math.sin(Math.PI * c);
  },
} as const;

/** "Tuner enters ±5 cents → Confirm, once per entry", with hysteresis: the reading must
 *  leave by more than exitCents (or go silent) before another entry can fire. */
export class InTuneEdge {
  private insideNow = false;
  constructor(private readonly enterCents = 5, private readonly exitCents = 8) {}

  get inside(): boolean { return this.insideNow; }

  update(cents: number | null): boolean {
    if (cents === null || Math.abs(cents) > this.exitCents) { this.insideNow = false; return false; }
    if (!this.insideNow && Math.abs(cents) <= this.enterCents) { this.insideNow = true; return true; }
    return false;
  }
}

/** Answer-verdict haptics: when verdicts newly appear, Confirm if every new one is correct,
 *  else Reject; null when nothing new was judged. */
export class VerdictEdge {
  private last: readonly (boolean | null)[] = [];

  update(verdicts: readonly (boolean | null)[]): HapticKind | null {
    let anyNew = false;
    let anyWrong = false;
    for (let i = 0; i < verdicts.length; i++) {
      const v = verdicts[i];
      const prev = i < this.last.length ? this.last[i] : null;
      if (v !== null && prev === null) {
        anyNew = true;
        if (!v) anyWrong = true;
      }
    }
    this.last = [...verdicts];
    if (!anyNew) return null;
    return anyWrong ? "Reject" : "Confirm";
  }
}
