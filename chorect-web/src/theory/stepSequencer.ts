// The ONE sequencer clock (review C6), shared by the drum looper, the metronome, the
// Blocks phrase sequencer and the rhythm-phrase looper. Mirror of
// theory/.../StepSequencer.kt — see there for the full design notes:
//  - absolute schedule in exact (fractional) frames on the audio clock (C4);
//  - horizon lookahead (~150 ms): a step's content is read only when it is queued (C2);
//  - stall guard: steps already past the grace window are walked silently, never burst;
//    a stall longer than SEQ_MAX_SKIP_STEPS resyncs to now (C1).
// Pure: the platform supplies the clock; tests drive it with a virtual clock.

/** The audio clock a StepSequencer runs on. sleepUntil only paces the wake-ups. */
export interface SequencerClock<E> {
  nowFrames(): number;
  scheduleAt(frame: number, event: E): void;
  sleepUntil(frame: number): Promise<void>;
}

export interface StepSink<E, C> {
  /** Play `event` at absolute `frame` (rounded once, here). A past frame plays at once. */
  event(frame: number, event: E): void;
  /** Deliver `cue` (a playhead update) once the clock reaches `frame`. */
  cue(frame: number, cue: C): void;
}

/** What a sequence plays. step() is called exactly once per step, in order — also for
 *  steps the stall guard skips (their emissions are dropped). */
export interface StepSource<E, C> {
  /** Emit step `index`'s events and cues; return its length in frames (≤ 0 ends it). */
  step(index: number, onsetFrame: number, sink: StepSink<E, C>): number;
  /** Upper bound on how far BEFORE its onset a step's event may be emitted. */
  maxEarlyFrames?(): number;
}

export const SEQ_DEFAULT_HORIZON_SEC = 0.15;
export const SEQ_DEFAULT_GRACE_SEC = 0.025;
export const SEQ_MAX_SLEEP_SEC = 0.05;
export const SEQ_MAX_SKIP_STEPS = 4096;

export class StepSequencer<E, C> {
  readonly horizonFrames: number;
  readonly graceFrames: number;
  nextOnsetFrame = 0;
  nextIndex = 0;
  finished = false;
  skippedSteps = 0;

  private cues: { frame: number; cue: C }[] = [];
  private clock: SequencerClock<E> | null = null;
  private dropping = false;
  private readonly sink: StepSink<E, C>;

  constructor(
    private readonly source: StepSource<E, C>,
    readonly sampleRate: number,
    horizonSec: number = SEQ_DEFAULT_HORIZON_SEC,
    graceSec: number = SEQ_DEFAULT_GRACE_SEC,
  ) {
    this.horizonFrames = horizonSec * sampleRate;
    this.graceFrames = graceSec * sampleRate;
    this.sink = {
      event: (frame: number, event: E) => {
        if (this.dropping) return;
        this.clock?.scheduleAt(Math.round(frame), event);
      },
      cue: (frame: number, cue: C) => {
        if (this.dropping) return;
        let i = this.cues.length;
        while (i > 0 && this.cues[i - 1].frame > frame) i--;
        this.cues.splice(i, 0, { frame, cue });
      },
    };
  }

  private early(): number { return this.source.maxEarlyFrames ? this.source.maxEarlyFrames() : 0; }

  /** (Re)start: step 0 sounds at `startFrame`. Pending cues are dropped. */
  start(startFrame: number): void {
    this.nextOnsetFrame = startFrame;
    this.nextIndex = 0;
    this.finished = false;
    this.skippedSteps = 0;
    this.cues = [];
  }

  /** Queue every step inside the horizon, deliver due cues, return the frame to wake at
   *  (Infinity once finished with no cue pending). */
  pump(clock: SequencerClock<E>, onCue: (c: C) => void): number {
    this.clock = clock;
    const now = clock.nowFrames();
    let skipped = 0;
    while (!this.finished && this.nextOnsetFrame < now - this.graceFrames) {
      if (skipped >= SEQ_MAX_SKIP_STEPS) { this.nextOnsetFrame = now; break; }
      this.advance(true);
      skipped++;
    }
    while (!this.finished && this.nextOnsetFrame - this.early() < now + this.horizonFrames) {
      this.advance(false);
    }
    while (this.cues.length > 0 && this.cues[0].frame <= now) {
      const c = this.cues.shift();
      if (c) onCue(c.cue);
    }
    const stepWake = this.finished ? Infinity : this.nextOnsetFrame - this.early() - this.horizonFrames;
    const cueWake = this.cues.length === 0 ? Infinity : this.cues[0].frame;
    const wake = Math.min(stepWake, cueWake);
    return wake === Infinity ? Infinity : Math.ceil(wake);
  }

  private advance(drop: boolean): void {
    this.dropping = drop;
    let len = 0;
    try { len = this.source.step(this.nextIndex, this.nextOnsetFrame, this.sink); }
    finally { this.dropping = false; }
    if (drop) this.skippedSteps++;
    if (!(len > 0)) { this.finished = true; return; }
    this.nextOnsetFrame += len;
    this.nextIndex++;
  }

  /** Drive until `isActive()` turns false or the sequence ends; naps are capped at
   *  SEQ_MAX_SLEEP_SEC so a stop or edit is noticed promptly. */
  async run(clock: SequencerClock<E>, isActive: () => boolean, onCue: (c: C) => void): Promise<void> {
    const maxSleep = Math.round(SEQ_MAX_SLEEP_SEC * this.sampleRate);
    while (isActive()) {
      const wake = this.pump(clock, onCue);
      if (!isActive() || wake === Infinity) break;
      const now = clock.nowFrames();
      await clock.sleepUntil(Math.max(Math.min(wake, now + maxSleep), now + 1));
    }
  }
}
