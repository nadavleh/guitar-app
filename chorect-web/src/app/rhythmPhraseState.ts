// Multi-bar rhythmic phrase generator + looper. Mirror of app/.../RhythmPhraseState.kt.
// Loops a generated phrase, clicking a synthesized woodblock on each onset (bar
// downbeats accented), and publishes currentSlot for the notation + grid playheads.

import { WebAudioEngine } from "../audio";
import { clickAt } from "./woodClick";
import { Kv } from "./session";
import {
  RhythmPhrase, generatePhrase, phraseOnsets, phraseTotalSlots, SLOTS_PER_BEAT,
  PHRASE_MIN_BARS, PHRASE_MAX_BARS, PHRASE_TIME_SIGNATURES, StepSink, StepSource,
} from "../theory";
import { runSequencer, SeqHit } from "./sequencerDriver";

export interface RhythmPhraseDeps {
  audio: WebAudioEngine;
  onChange: () => void;
}

export class RhythmPhraseState {
  bars = 2;
  beatsPerBar = 2;
  bpm = 30;
  phrase: RhythmPhrase | null = null;
  isPlaying = false;
  currentSlot = -1;

  /** Background metronome: soft, LOWER-pitched clicks on the beats (higher of
   *  the two on bar downbeats) so it reads under the phrase's woodblock. */
  metronomeOn = false;
  toggleMetronome(): void { this.metronomeOn = !this.metronomeOn; this.deps.onChange(); }

  private token = 0;
  private onsetAccent = new Map<number, boolean>();
  constructor(private deps: RhythmPhraseDeps) {}

  /** Clicks are built lazily at the ENGINE's rate — see clickAt(). */
  private get click(): Float32Array { return clickAt(2000, 45, this.deps.audio.sampleRate); }
  private get accentClick(): Float32Array { return clickAt(2800, 45, this.deps.audio.sampleRate); }
  private get mClick(): Float32Array { return clickAt(1000, 45, this.deps.audio.sampleRate); }
  private get mAccent(): Float32Array { return clickAt(1400, 45, this.deps.audio.sampleRate); }

  generate(): void {
    this.stop();
    const p = generatePhrase(this.bars, this.beatsPerBar);
    this.phrase = p;
    this.onsetAccent = new Map(phraseOnsets(p).map((o) => [o.slot, o.accent]));
    this.deps.onChange();
  }

  changeBars(v: number): void {
    this.bars = Math.min(Math.max(v, PHRASE_MIN_BARS), PHRASE_MAX_BARS);
    this.generate();
  }
  changeBeatsPerBar(v: number): void {
    if (PHRASE_TIME_SIGNATURES.includes(v)) { this.beatsPerBar = v; this.generate(); }
  }
  setBpm(v: number): void { this.bpm = Math.round(Math.min(Math.max(v, 10), 300)); this.deps.onChange(); }

  toggle(): void { if (this.isPlaying) this.stop(); else this.start(); }

  start(): void {
    let p = this.phrase;
    if (!p) { this.generate(); p = this.phrase; }
    if (!p || this.isPlaying) return;
    this.isPlaying = true;
    this.deps.onChange();
    this.loop(p, ++this.token);
  }

  stop(): void {
    this.token++;
    this.isPlaying = false;
    this.currentSlot = -1;
    this.deps.onChange();
  }

  /** One StepSequencer step per 16th slot of `p`; tempo and metronome read live. */
  private loop(p: RhythmPhrase, token: number): void {
    const audio = this.deps.audio;
    const total = phraseTotalSlots(p);
    const source: StepSource<SeqHit, number> = {
      step: (index: number, onsetFrame: number, sink: StepSink<SeqHit, number>): number => {
        const slot = index % total;
        const accent = this.onsetAccent.get(slot);
        if (accent !== undefined) {
          sink.event(onsetFrame, { samples: accent ? this.accentClick : this.click, gain: accent ? 1.0 : 0.72 });
        }
        // Background metronome on the beats (soft; bar downbeats slightly higher).
        if (this.metronomeOn && slot % SLOTS_PER_BEAT === 0) {
          const bar = slot % (p.beatsPerBar * SLOTS_PER_BEAT) === 0;
          sink.event(onsetFrame, { samples: bar ? this.mAccent : this.mClick, gain: bar ? 0.55 : 0.4 });
        }
        sink.cue(onsetFrame, slot);
        return (60 / this.bpm) / SLOTS_PER_BEAT * audio.sampleRate;
      },
    };
    runSequencer(audio, source, {
      playing: () => this.isPlaying && token === this.token,
      onCue: (slot) => { this.currentSlot = slot; this.deps.onChange(); },
    });
  }

  // ---- Saved session (see session.ts) ----
  exportSession(): string {
    return Kv.encode({
      bars: `${this.bars}`, beats: `${this.beatsPerBar}`, bpm: `${this.bpm}`, metro: Kv.b(this.metronomeOn),
    });
  }
  importSession(raw: string): void {
    const m = Kv.decode(raw);
    const oldBars = this.bars;
    const oldBeats = this.beatsPerBar;
    const bars = Kv.int(m.get("bars"));
    if (bars !== null) this.bars = Math.min(Math.max(bars, PHRASE_MIN_BARS), PHRASE_MAX_BARS);
    const beats = Kv.int(m.get("beats"));
    if (beats !== null && PHRASE_TIME_SIGNATURES.includes(beats)) this.beatsPerBar = beats;
    const bpm = Kv.int(m.get("bpm"));
    if (bpm !== null) this.bpm = Math.min(Math.max(bpm, 10), 300);
    const metro = Kv.bool(m.get("metro"));
    if (metro !== null) this.metronomeOn = metro;
    // A phrase already on screen no longer fits a changed bar/beat count: draw a new one.
    if (this.phrase && (this.bars !== oldBars || this.beatsPerBar !== oldBeats)) this.generate();
    else this.deps.onChange();
  }
}

