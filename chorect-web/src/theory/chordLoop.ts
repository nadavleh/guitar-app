// Chord loops on the shared StepSequencer (review C5). Mirror of
// theory/src/main/kotlin/app/guitar/theory/ChordLoop.kt — see there for the notes.
// Bar lengths are EXACT fractional frames (no `60000 / bpm` truncation) and every chord
// is placed on the audio clock, so a loop never drifts.

import { StepSink, StepSource } from "./stepSequencer";
import { CarMode } from "./carMode";

export const ChordTiming = {
  /** Exact frames per beat at `bpm`. */
  beatFrames(bpm: number, sampleRate: number): number { return 60 * sampleRate / bpm; },
  /** Exact frames per bar of `beats` beats. */
  barFrames(bpm: number, sampleRate: number, beats = 4): number { return beats * (60 * sampleRate / bpm); },
  /** Frames for a whole number of ms (the Car-mode beep spacing). */
  msFrames(ms: number, sampleRate: number): number { return ms * sampleRate / 1000; },
  /** A chord's sustain: `fraction` of a step `stepFrames` long, at least `minMs`. */
  sustainMillis(stepFrames: number, sampleRate: number, fraction = 0.9, minMs = 200): number {
    return Math.max(Math.trunc(stepFrames * 1000 / sampleRate * fraction), minMs);
  },
};

/** One step of a scripted sequence: `events` sound at the step onset, `cue` is delivered
 *  when the clock reaches it, the next step starts `lengthFrames` later. */
export interface ScriptStep<E, C> {
  readonly lengthFrames: number;
  readonly events: ReadonlyArray<E>;
  readonly cue: C | null;
}

/** StepSource driven by a step function; `next` returning null ENDS the sequence, and
 *  `endCue` (if any) is delivered at the END of the last step. */
export class ScriptSource<E, C> implements StepSource<E, C> {
  constructor(
    private readonly endCue: C | null,
    private readonly next: (index: number) => ScriptStep<E, C> | null,
  ) {}
  step(index: number, onsetFrame: number, sink: StepSink<E, C>): number {
    const s = this.next(index);
    if (s === null || !(s.lengthFrames > 0)) {
      if (this.endCue !== null) sink.cue(onsetFrame, this.endCue);
      return 0;
    }
    for (const e of s.events) sink.event(onsetFrame, e);
    if (s.cue !== null) sink.cue(onsetFrame, s.cue);
    return s.lengthFrames;
  }
}

/** A Car-mode sequence step: a lead-in beep, a bar of a round (round 1-based), or the end. */
export type CarStep =
  | { readonly kind: "beep"; readonly k: number }
  | { readonly kind: "bar"; readonly round: number; readonly slot: number }
  | { readonly kind: "end" };

/** Car-mode exercise timeline (mirror of Kotlin CarSchedule): BEEPS beeps BEEP_GAP_MS
 *  apart, chord 1 exactly one gap after the last beep, then ROUNDS passes of `slots`. */
export const CarSchedule = {
  stepAt(index: number, slots: number): CarStep {
    if (index < CarMode.BEEPS) return { kind: "beep", k: index };
    if (slots <= 0) return { kind: "end" };
    const k = index - CarMode.BEEPS;
    const round = Math.floor(k / slots) + 1;
    if (round > CarMode.ROUNDS) return { kind: "end" };
    return { kind: "bar", round, slot: k % slots };
  },
};
