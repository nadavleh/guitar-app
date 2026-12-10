// THE haptics + motion helper (GUI_DESIGN.md §5). Android twin: app/.../FeedbackFx.kt; the
// shared spec is ../theory/feedbackSpec.ts. Every vibration goes through haptic() (pinned by
// theory FeedbackSpecTest), and only from a UI input handler — never from a sequencer / beat
// callback, so the motor never buzzes on the beat of a playing loop.
//
// The UI rebuilds its DOM on every state change, so a CSS animation class on a fresh element
// would replay on each unrelated re-render. fxOnce() therefore plays an effect only when its
// (slot, token) pair is new; tweens start from the value the slot last showed.

import type { HapticKind } from "../theory/feedbackSpec";
import { MotionSpec, VerdictEdge } from "../theory/feedbackSpec";

let hapticsOn = true;
let reduceSetting = false;

/** Called by AppState whenever the persisted switches change (and on load). */
export function setFeedbackPrefs(haptics: boolean, reduceMotion: boolean): void {
  hapticsOn = haptics;
  reduceSetting = reduceMotion;
  if (typeof document !== "undefined") document.documentElement.classList.toggle("reduce-motion", reducedMotion());
}

/** Settings "Reduce motion" OR the OS prefers-reduced-motion (the web's animator scale 0). */
export function reducedMotion(): boolean {
  const os = typeof window !== "undefined" && typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  return MotionSpec.reduced(reduceSetting, os ? 0 : 1);
}

/** Vibration pattern (ms) per kind. Absent APIs (iOS Safari, desktop) are silently skipped. */
const PATTERN: Record<HapticKind, number | number[]> = {
  Tick: 8,
  Confirm: 18,
  Reject: [30, 50, 30],
  LongPress: 25,
};

export function haptic(kind: HapticKind): void {
  if (!hapticsOn || typeof navigator === "undefined" || typeof navigator.vibrate !== "function") return;
  try { navigator.vibrate(PATTERN[kind]); } catch { /* not allowed before a user gesture: skip */ }
}

const played = new Map<string, string>();

/** Add the one-shot CSS effect `cls` to `node` only when `slot`'s `token` is new (the
 *  first sighting of a slot just records it, so opening a screen plays nothing). */
export function fxOnce(node: HTMLElement, cls: string, slot: string, token: string): void {
  const prev = played.get(slot);
  played.set(slot, token);
  if (prev === undefined || prev === token || reducedMotion()) return;
  node.classList.add(cls);
}

/** Answer motion: pulse when correct, shake when wrong, once per newly judged answer.
 *  `slot` names the answer cell (e.g. "prog-bar-2"); `question` keys the question. */
export function answerFx(node: HTMLElement, slot: string, question: string, verdict: boolean | null): void {
  const token = verdict === null ? `${question}:-` : `${question}:${verdict}`;
  if (verdict === null) { played.set(slot, token); return; }
  // Only a change FROM unjudged animates (not a screen opening on a judged answer).
  const prev = played.get(slot);
  if (prev !== `${question}:-`) { played.set(slot, token); return; }
  fxOnce(node, verdict ? "fx-correct" : "fx-wrong", slot, token);
}

/** Selection background tween: mark a chip / segment that just became selected. */
export function selectionFx(node: HTMLElement, slot: string, selected: string): void {
  fxOnce(node, "fx-sel", slot, selected);
}

const verdictEdges = new Map<string, { key: string; edge: VerdictEdge }>();

/** Confirm / Reject when verdicts newly appear for `slot` (re-primed when `key` changes,
 *  e.g. Prev onto an answered question is silent). Call from the render of the answer UI. */
export function verdictHaptics(slot: string, key: string, verdicts: readonly (boolean | null)[]): void {
  const cur = verdictEdges.get(slot);
  if (cur === undefined || cur.key !== key) {
    const edge = new VerdictEdge();
    edge.update(verdicts);
    verdictEdges.set(slot, { key, edge });
    return;
  }
  const k = cur.edge.update(verdicts);
  if (k !== null) haptic(k);
}

const lastProgress = new Map<string, number>();

/** Progress bar value tween (300 ms): the bar starts at the width this slot last showed
 *  and transitions to `pct`. */
export function tweenWidth(bar: HTMLElement, slot: string, pct: number): void {
  const from = lastProgress.get(slot);
  lastProgress.set(slot, pct);
  if (from === undefined || from === pct || reducedMotion()) { bar.style.width = `${pct}%`; return; }
  bar.style.width = `${from}%`;
  bar.style.transition = `width ${MotionSpec.PROGRESS_TWEEN_MS}ms ease-out`;
  requestAnimationFrame(() => { requestAnimationFrame(() => { bar.style.width = `${pct}%`; }); });
}
