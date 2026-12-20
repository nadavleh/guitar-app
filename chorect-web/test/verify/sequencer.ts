// Area "sequencer": virtual-clock checks of the shared StepSequencer (review C6/C1/C2).
// Mirror of theory/src/jvmTest/.../StepSequencerTest.kt. Run alone: npm run verify -- sequencer

import {
  StepSequencer, StepSource, StepSink, SequencerClock, SEQ_MAX_SKIP_STEPS,
  PercussionMeter, swungSlotMsExact, swungOnsetMsExact, slotMsExact,
  ChordTiming, ScriptSource, CarSchedule, CarStep, CarMode,
} from "../../src/theory";
import { check } from "./harness";

const SR = 48000;

class VirtualClock implements SequencerClock<number> {
  now = 0;
  /** [frame, event, now-at-scheduling] */
  scheduled: [number, number, number][] = [];
  nowFrames(): number { return this.now; }
  scheduleAt(frame: number, event: number): void { this.scheduled.push([frame, event, this.now]); }
  sleepUntil(frame: number): Promise<void> { if (frame > this.now) this.now = frame; return Promise.resolve(); }
}

class Steps implements StepSource<number, number> {
  constructor(public len: (i: number) => number, private early = 0, private cueLead = 0) {}
  step(index: number, onsetFrame: number, sink: StepSink<number, number>): number {
    sink.event(onsetFrame, index);
    sink.cue(onsetFrame - this.cueLead, index);
    return this.len(index);
  }
  maxEarlyFrames(): number { return this.early; }
}

function drive<C>(seq: StepSequencer<number, C>, clock: VirtualClock, until: number, onCue: (c: C) => void = () => {}): void {
  while (clock.now < until) {
    const wake = seq.pump(clock, onCue);
    if (wake === Infinity) break;
    clock.now = Math.max(clock.now + 1, Math.min(wake, until));
  }
}

export function run(): void {
  {
    const clock = new VirtualClock();
    const seq = new StepSequencer(new Steps(() => 60 / 120 * SR), SR);
    seq.start(0);
    drive(seq, clock, 10 * SR);
    check("seq: constant tempo onsets are exact frames",
      clock.scheduled.length >= 20 && clock.scheduled.every(([f], i) => f === i * 24000));
  }
  {
    const clock = new VirtualClock();
    const len = 60 / 140 * SR;
    const seq = new StepSequencer(new Steps(() => len), SR);
    seq.start(100);
    drive(seq, clock, 300 * SR);
    check("seq: fractional beat never drifts (300 s at 140 bpm)",
      clock.scheduled.every(([f, ev], i) => ev === i && f === Math.round(100 + i * len)));
  }
  {
    const clock = new VirtualClock();
    const seq = new StepSequencer(new Steps(() => 60 / 300 / 4 * SR), SR);
    seq.start(0);
    drive(seq, clock, 5 * SR);
    check("seq: events queued inside the horizon, never late",
      clock.scheduled.every(([f, , at]) => f >= at && f - at <= seq.horizonFrames + 1));
  }
  {
    const clock = new VirtualClock();
    let bpm = 100;
    const seq = new StepSequencer(new Steps(() => 60 / bpm * SR), SR);
    seq.start(0);
    drive(seq, clock, 3 * SR);
    const before = clock.scheduled.length;
    bpm = 150;
    drive(seq, clock, 8 * SR);
    const f = clock.scheduled.map((s) => s[0]);
    let ok = f[before] - 3 * SR <= seq.horizonFrames + 28800;
    for (let i = 1; i < before; i++) ok = ok && f[i] - f[i - 1] === 28800;
    for (let i = before + 1; i < f.length; i++) ok = ok && f[i] - f[i - 1] === 19200;
    check("seq: tempo change applies from the next queued step", ok);
  }
  {
    const clock = new VirtualClock();
    const meter = PercussionMeter.DEFAULT;
    const n = meter.totalSlots;
    const seq = new StepSequencer(new Steps((i) => swungSlotMsExact(i % n, 90, 60, meter) / 1000 * SR), SR);
    seq.start(0);
    drive(seq, clock, 8 * SR);
    check("seq: swing onsets on the exact swung grid", clock.scheduled.every(([f], i) => {
      const ms = Math.floor(i / n) * slotMsExact(90) * n +
        swungOnsetMsExact(i % n, 90, 60, meter) - swungOnsetMsExact(0, 90, 60, meter);
      return Math.abs(ms / 1000 * SR - f) <= 1;
    }));
  }
  {
    const clock = new VirtualClock();
    const seq = new StepSequencer(new Steps(() => 12000), SR);
    seq.start(0);
    drive(seq, clock, 2 * SR);
    const before = clock.scheduled.length;
    clock.now += 3 * SR;                       // frozen for 3 s
    seq.pump(clock, () => {});
    const burst = clock.scheduled.slice(before);
    check("seq: stall skips missed steps (no burst)",
      burst.length <= Math.floor(seq.horizonFrames / 12000) + 2 &&
      burst.every(([f]) => f >= clock.now - seq.graceFrames) && seq.skippedSteps >= 10);
    check("seq: stall keeps the grid and the step count",
      clock.scheduled.every(([f]) => f % 12000 === 0) && burst[0][1] === Math.round(burst[0][0] / 12000));
  }
  {
    const clock = new VirtualClock();
    const seq = new StepSequencer(new Steps(() => 1000), SR);
    seq.start(0);
    drive(seq, clock, SR);
    clock.now += (SEQ_MAX_SKIP_STEPS + 50) * 1000;
    const before = clock.scheduled.length;
    seq.pump(clock, () => {});
    const next = clock.scheduled.slice(before);
    check("seq: very long stall resyncs to now",
      next.length > 0 && next.every(([f]) => f >= clock.now) && next.length <= Math.floor(seq.horizonFrames / 1000) + 1);
  }
  {
    const clock = new VirtualClock();
    const len = 60 / 10 / 4 * SR;
    const early = 0.4 * len;
    const src: StepSource<number, number> = {
      step: (index, onset, sink) => { sink.event(onset - early, index); return len; },
      maxEarlyFrames: () => early,
    };
    const seq = new StepSequencer(src, SR);
    seq.start(Math.floor(early) + 1);
    drive(seq, clock, 40 * SR);
    check("seq: anticipated (early) events are queued in time", clock.scheduled.every(([f, , at]) => f >= at));
  }
  {
    const clock = new VirtualClock();
    const seq = new StepSequencer(new Steps(() => 6000, 0, 1000), SR);
    seq.start(2000);
    const got: [number, number][] = [];
    drive(seq, clock, SR, (c) => got.push([c, clock.now]));
    check("seq: cues in order, each delivered at its frame",
      got.length >= 7 && got.every(([c, at], i) => c === i && at === 2000 + i * 6000 - 1000));
  }
  {
    const clock = new VirtualClock();
    const seq = new StepSequencer(new Steps((i) => (i < 3 ? 4800 : 0)), SR);
    seq.start(0);
    drive(seq, clock, SR);
    check("seq: a source can end the sequence",
      seq.finished && clock.scheduled.map((s) => s[0]).join(",") === "0,4800,9600,14400");
  }

  chordLoops();
}

/** Review C5: chord loops on the StepSequencer. Mirror of Kotlin ChordLoopTest. */
class StrClock implements SequencerClock<string> {
  now = 0;
  scheduled: [number, string][] = [];
  nowFrames(): number { return this.now; }
  scheduleAt(frame: number, event: string): void { this.scheduled.push([frame, event]); }
  sleepUntil(frame: number): Promise<void> { if (frame > this.now) this.now = frame; return Promise.resolve(); }
}

/** Pump with jittery wake-ups (each 0-37 ms late). */
function driveJitter<C>(seq: StepSequencer<string, C>, clock: StrClock, until: number, onCue: (at: number, c: C) => void = () => {}): void {
  let k = 0;
  while (clock.now < until) {
    const wake = seq.pump(clock, (c) => onCue(clock.now, c));
    if (wake === Infinity) break;
    const jitter = Math.floor(((k++ * 7919) % 38) * SR / 1000);
    clock.now = Math.max(clock.now + 1, Math.min(wake + jitter, until));
  }
}

function chordLoops(): void {
  check("chordLoop: exact bar length (no ms truncation)",
    Math.abs(ChordTiming.barFrames(140, SR) - 4 * 60 * SR / 140) < 1e-6 && ChordTiming.sustainMillis(ChordTiming.barFrames(140, SR), SR) === 1542 &&
    ChordTiming.sustainMillis(100, SR) === 200);
  {
    const clock = new StrClock();
    const bar = ChordTiming.barFrames(140, SR);
    const src = new ScriptSource<string, number>(null, (i) => ({ lengthFrames: bar, events: [`chord${i}`], cue: i }));
    const seq = new StepSequencer(src, SR);
    seq.start(960);
    driveJitter(seq, clock, 960 + 100 * bar + 1);
    check("chordLoop: 100 bars at 140 BPM land on exact frames despite late wake-ups",
      clock.scheduled.length >= 100 &&
      clock.scheduled.slice(0, 100).every(([f, e], i) => e === `chord${i}` && f === Math.round(960 + i * bar)));
  }
  {
    const clock = new StrClock();
    const slots = 4;
    const bar = ChordTiming.barFrames(140, SR);
    const gap = ChordTiming.msFrames(CarMode.BEEP_GAP_MS, SR);
    const endCue: CarStep = { kind: "end" };
    const src = new ScriptSource<string, CarStep>(endCue, (index) => {
      const st = CarSchedule.stepAt(index, slots);
      if (st.kind === "beep") return { lengthFrames: gap, events: [`beep${st.k}`], cue: null };
      if (st.kind === "end") return null;
      return { lengthFrames: bar, events: [`r${st.round}s${st.slot}`], cue: st };
    });
    const seq = new StepSequencer(src, SR);
    seq.start(1000);
    const cues: [number, CarStep][] = [];
    driveJitter(seq, clock, 200 * SR, (at, c) => cues.push([at, c]));
    const s = clock.scheduled;
    check("car: beeps then chord 1", s.slice(0, 4).map((x) => x[1]).join(",") === "beep0,beep1,beep2,r1s0");
    check("car: chord 1 lands exactly one gap after beep 3",
      s[3][0] - s[2][0] === Math.round(gap) && s[3][0] === Math.round(1000 + CarMode.LEAD_IN_MS * SR / 1000));
    check("car: every bar of every round exact",
      s.length === CarMode.BEEPS + CarMode.ROUNDS * slots &&
      s.slice(CarMode.BEEPS).every(([f], k) => f === Math.round(1000 + 3 * gap + k * bar)));
    const last = cues[cues.length - 1];
    check("car: End cue after the last bar is over",
      seq.finished && last !== undefined && last[1].kind === "end" &&
      last[0] >= Math.round(1000 + 3 * gap + CarMode.ROUNDS * slots * bar));
    check("car: schedule map",
      CarSchedule.stepAt(0, 4).kind === "beep" && JSON.stringify(CarSchedule.stepAt(8, 4)) === JSON.stringify({ kind: "bar", round: 2, slot: 1 }) &&
      CarSchedule.stepAt(3 + CarMode.ROUNDS * 4, 4).kind === "end" && CarSchedule.stepAt(3, 0).kind === "end");
  }
}
