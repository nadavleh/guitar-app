// Platform glue for the shared StepSequencer (review C6/C2). Mirror of
// app/.../SequencerDriver.kt: the clock is the AudioContext's own (frames =
// currentTime × sampleRate), onsets go to playSamples(…, when) as absolute times, and
// the wake-ups come from a tiny Web Worker interval — background tabs clamp main-thread
// timers to ≥ 1 s, but not a dedicated worker's, so a groove keeps its lookahead when
// the tab loses focus. Falls back to plain setTimeout where Worker/Blob is unavailable
// (e.g. the Node verify run).

import { WebAudioEngine } from "../audio";
import { SequencerClock, StepSequencer, StepSource } from "../theory";

/** One drum/click hit: a cached one-shot buffer, its gain and self-choke key. */
export interface SeqHit {
  readonly samples: Float32Array;
  readonly gain: number;
  readonly chokeKey?: string;
}

/** Lead before step 0 so the first hit is scheduled, not already late. */
export const SEQ_START_LEAD_SEC = 0.02;

const TICK_MS = 25;
const tickListeners = new Set<() => void>();
/** undefined = not tried yet; null = unavailable (use setTimeout alone). */
let tickWorker: Worker | null | undefined;

function ensureTickWorker(): Worker | null {
  if (tickWorker !== undefined) return tickWorker;
  tickWorker = null;
  try {
    if (typeof Worker === "undefined" || typeof Blob === "undefined" ||
      typeof URL === "undefined" || typeof URL.createObjectURL !== "function") return null;
    // Ticks only while someone is waiting ("start"/"stop"), so an idle app costs nothing.
    const src = `var id=null;onmessage=function(e){if(e.data==="start"){if(id===null)id=setInterval(function(){postMessage(0)},${TICK_MS});}` +
      `else if(id!==null){clearInterval(id);id=null;}};`;
    const w = new Worker(URL.createObjectURL(new Blob([src], { type: "text/javascript" })));
    w.onmessage = () => { for (const fn of [...tickListeners]) fn(); };
    tickWorker = w;
  } catch {
    tickWorker = null;
  }
  return tickWorker;
}

/** Resolve after `ms`: on the main-thread timer or the worker tick, whichever comes first. */
export function wakeAfter(ms: number): Promise<void> {
  const worker = ensureTickWorker();
  return new Promise<void>((resolve) => {
    const deadline = Date.now() + ms;
    let done = false;
    let timer: ReturnType<typeof setTimeout> | null = null;
    const finish = () => {
      if (done) return;
      done = true;
      if (timer !== null) clearTimeout(timer);
      if (tickListeners.delete(onTick) && tickListeners.size === 0 && worker) worker.postMessage("stop");
      resolve();
    };
    const onTick = () => { if (Date.now() >= deadline - 2) finish(); };
    if (worker) {
      if (tickListeners.size === 0) worker.postMessage("start");
      tickListeners.add(onTick);
    }
    timer = setTimeout(finish, Math.max(ms, 0));
  });
}

/** StepSequencer clock on the AudioContext. */
export class EngineSequencerClock implements SequencerClock<SeqHit> {
  constructor(private readonly audio: WebAudioEngine) {}
  nowFrames(): number { return this.audio.now() * this.audio.sampleRate; }
  scheduleAt(frame: number, e: SeqHit): void {
    this.audio.playSamples(e.samples, e.gain, frame / this.audio.sampleRate, e.chokeKey);
  }
  sleepUntil(frame: number): Promise<void> {
    return wakeAfter((frame - this.nowFrames()) / this.audio.sampleRate * 1000);
  }
}

/** A scheduled engine call (review C5), the chord loops' event type: receives the
 *  ABSOLUTE AudioContext time (s) its step belongs to and passes it to a time-accurate
 *  engine method (playChord(…, when), chokeChords(when), playSamples(…, when)). */
export type SeqAction = (when: number) => void;

/** StepSequencer clock whose events are SeqActions. Mirror of Kotlin ActionSequencerClock. */
export class ActionSequencerClock implements SequencerClock<SeqAction> {
  constructor(private readonly audio: WebAudioEngine) {}
  nowFrames(): number { return this.audio.now() * this.audio.sampleRate; }
  scheduleAt(frame: number, e: SeqAction): void { e(frame / this.audio.sampleRate); }
  sleepUntil(frame: number): Promise<void> {
    return wakeAfter((frame - this.nowFrames()) / this.audio.sampleRate * 1000);
  }
}

export interface SequencerRun<C> {
  playing: () => boolean;
  onCue: (c: C) => void;
  /** Called when the source ends the sequence by itself (while still playing). */
  onFinished?: () => void;
  startLeadSec?: number;
}

/** Run `source` until `playing()` turns false (or the source ends it). */
export function runSequencer<C>(audio: WebAudioEngine, source: StepSource<SeqHit, C>, opts: SequencerRun<C>): void {
  runSequencerOn(new EngineSequencerClock(audio), audio.sampleRate, source, opts);
}

/** runSequencer for scheduled engine calls (the chord loops, review C5). */
export function runActionSequencer<C>(audio: WebAudioEngine, source: StepSource<SeqAction, C>, opts: SequencerRun<C>): void {
  runSequencerOn(new ActionSequencerClock(audio), audio.sampleRate, source, opts);
}

/** The shared driver loop, for any event type / clock. */
export function runSequencerOn<E, C>(clock: SequencerClock<E>, sr: number, source: StepSource<E, C>, opts: SequencerRun<C>): void {
  const seq = new StepSequencer<E, C>(source, sr);
  seq.start(clock.nowFrames() + (opts.startLeadSec ?? SEQ_START_LEAD_SEC) * sr);
  void (async () => {
    await seq.run(clock, opts.playing, opts.onCue);
    if (seq.finished && opts.playing() && opts.onFinished) opts.onFinished();
  })();
}
