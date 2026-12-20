// State + play loop for the guitar "Guitar practice" trainer (web).
// Two sections, chosen from the dropdown at the top of the screen:
//   Scales — the CAGED boxes, with tabs Practice (the guided 34-step run),
//            Challenge (random unscored prompts) and Explore (position browser).
//   Triads — the 24 close-voiced triad inversions, top string group first.
// Mirrored on Android (CagedTrainerState.kt). Standard tuning, guitar only.
// Spec: docs/superpowers/specs/2026-07-25-*.

import {
  PitchClass, fpKey, noteAt, standard,
  CagedBox, CAGED_BOXES, CagedMode, ScaleSubset, CagedNote,
  triadRun, TriadShape, resolveBox, boxWindow, DrillStep, PRACTICE_RUN, patternCount,
  explorePositions, ExplorePosition, ChordTiming, ScriptSource, ScriptStep,
} from "../theory";
import { WebAudioEngine } from "../audio";
import { Kv } from "./session";
import { runActionSequencer, SeqAction } from "./sequencerDriver";

export type TrainerSection = "scales" | "triads";
export type TrainerTab = "practice" | "challenge" | "explore";
export type ExploreScale = "major" | "minor" | "pentatonic";

/** Playhead cue of the play loop (delivered as each beat sounds). */
type CagedCue = { readonly triad: number } | { readonly drill: number; readonly key: string | null };

/** One beat of a Practice drill: a note of the up+down sweep (or a count-in click). */
interface DrillBeat { readonly midi: number; readonly key: string | null; readonly choke: boolean; readonly click: boolean }

export interface ChallengePrompt {
  key: PitchClass;
  box: CagedBox;
  mode: CagedMode;
  subset: ScaleSubset;
  pattern: number;
}

export class CagedTrainerState {
  section: TrainerSection = "scales";
  tab: TrainerTab = "practice";
  key: PitchClass = 7;          // G
  bpm = 80;
  audioDemo = true;             // Practice: play notes vs metronome-only
  reveal = false;               // Challenge: overlay the scale on the neck
  isPlaying = false;
  stepIndex = 0;                // Practice: 0..33, one per diagram on the sheet
  challenge: ChallengePrompt | null = null;
  /** fpKey of the note currently sounding in a Practice sweep (or null). */
  activeKey: string | null = null;
  /** Index 0..23 of the triad currently sounding, or -1. */
  activeTriad = -1;
  /** Explore tab: which scale + which position is shown. */
  exploreScale: ExploreScale = "major";
  explorePos = 0;

  readonly tuning = standard;
  private token = 0;

  constructor(private audio: WebAudioEngine, private onChange: () => void) {}

  private notify() { this.onChange(); }

  // ---- Practice derivations (the 5 CAGED boxes, shapes straight off the sheet) ----

  /** The guided run — 34 steps, one per diagram on the sheet. */
  get run(): DrillStep[] { return PRACTICE_RUN; }
  get stepCount(): number { return this.run.length; }
  get step(): DrillStep { return this.run[Math.min(Math.max(this.stepIndex, 0), this.stepCount - 1)]; }
  get box(): CagedBox { return this.step.box; }
  /** Position of the current step within its own box, and that box's length. */
  get drillIndex(): number { return this.stepIndex - this.run.findIndex((s) => s.box === this.step.box); }
  get drillCount(): number { return this.run.filter((s) => s.box === this.step.box).length; }

  practiceNotes(): CagedNote[] {
    return this.practiceNotesFor(Math.min(Math.max(this.stepIndex, 0), this.stepCount - 1));
  }

  /** The notes of drill step d of the run (the play loop queues a step ahead). */
  private practiceNotesFor(d: number): CagedNote[] {
    const st = this.run[d];
    return resolveBox(this.key, st.box, st.mode, st.subset, this.tuning, 22, st.pattern);
  }

  private drillBeats(d: number): DrillBeat[] {
    if (!this.audioDemo) {
      // metronome only: 1 bar of high short "clicks", pattern shown statically
      return [0, 1, 2, 3].map((b) => ({ midi: b === 0 ? 96 : 91, key: null, choke: false, click: true }));
    }
    const notes = this.practiceNotesFor(d).slice().sort((a, b) =>
      noteAt(this.tuning, a.position).midi - noteAt(this.tuning, b.position).midi);
    const sweep = [...notes, ...notes.slice(0, -1).reverse()];
    // A guided-run sweep is one note at a time: each note damps the previous pluck.
    return sweep.map((n) => ({ midi: noteAt(this.tuning, n.position).midi, key: fpKey(n.position), choke: true, click: false }));
  }

  /** The fret span the current shape occupies, for the label under the neck. */
  practiceWindow(): [number, number] {
    const st = this.step;
    return boxWindow(this.key, st.box, this.tuning, st.mode, st.subset, st.pattern);
  }

  triadSequence(): { quality: "maj" | "min"; shape: TriadShape }[] {
    return triadRun(this.key, this.tuning);
  }

  // ---- Setters ----
  setSection(sec: TrainerSection) { if (sec === this.section) return; this.stop(); this.section = sec; this.notify(); }
  setTab(t: TrainerTab) { if (t === this.tab) return; this.stop(); this.tab = t; this.notify(); }
  setKey(pc: PitchClass) { this.key = (((pc % 12) + 12) % 12) as PitchClass; this.resetPlayback(); this.notify(); }
  randomKey() { this.setKey(Math.floor(Math.random() * 12) as PitchClass); }
  setBpm(v: number) { this.bpm = Math.min(Math.max(Math.round(v), 30), 240); this.notify(); }
  toggleAudioDemo() { this.audioDemo = !this.audioDemo; this.notify(); }
  toggleReveal() { this.reveal = !this.reveal; this.notify(); }
  setStep(i: number) { this.stepIndex = Math.min(Math.max(i, 0), this.stepCount - 1); this.resetPlayback(); this.notify(); }
  nudgeStep(d: number) { this.setStep(this.stepIndex + d); }
  /** Jump to the first step of a box (the box scroller). */
  jumpToBox(box: CagedBox) {
    const i = this.run.findIndex((s) => s.box === box);
    if (i >= 0) this.setStep(i);
  }

  nextChallenge() {
    const boxes = CAGED_BOXES;
    const box = boxes[Math.floor(Math.random() * boxes.length)];
    const mode = Math.random() < 0.5 ? CagedMode.Major : CagedMode.Minor;
    const subset = Math.random() < 0.5 ? ScaleSubset.FullScale : ScaleSubset.Pentatonic;
    this.challenge = {
      key: Math.floor(Math.random() * 12) as PitchClass,
      box, mode, subset,
      pattern: Math.floor(Math.random() * patternCount(box, mode, subset)) + 1,
    };
    this.reveal = false;
    this.notify();
  }

  private resetPlayback() { this.activeKey = null; this.activeTriad = -1; }

  /** Manually step to a triad (Triads tab scroller): stops any loop, selects it,
   *  and plucks it once. */
  setTriad(i: number) {
    if (this.isPlaying) this.stop();
    const seq = this.triadSequence();
    if (seq.length === 0) return;
    this.activeTriad = ((i % seq.length) + seq.length) % seq.length;
    const { shape } = seq[this.activeTriad];
    const midis = shape.strings.map((s, k) => noteAt(this.tuning, { stringIndex: s, fret: shape.frets[k] }).midi);
    this.audio.playChord(midis, 18, 800);
    this.notify();
  }
  nudgeTriad(d: number) { this.setTriad((this.activeTriad < 0 ? 0 : this.activeTriad) + d); }

  // ---- Explore (browse the SHEET's boxes, the same shapes the Guided run drills) ----
  /** Pentatonic browses the MINOR pentatonic boxes — what the button showed before. */
  private exploreModeSubset(): [CagedMode, ScaleSubset] {
    if (this.exploreScale === "major") return [CagedMode.Major, ScaleSubset.FullScale];
    if (this.exploreScale === "minor") return [CagedMode.Minor, ScaleSubset.FullScale];
    return [CagedMode.Minor, ScaleSubset.Pentatonic];
  }
  explorePositionsList(): ExplorePosition[] {
    const [mode, subset] = this.exploreModeSubset();
    return explorePositions(this.key, mode, subset, this.tuning);
  }
  setExploreScale(s: ExploreScale) { this.exploreScale = s; this.explorePos = 0; this.notify(); }
  setExplorePos(i: number) {
    const n = this.explorePositionsList().length;
    this.explorePos = n ? (((i % n) + n) % n) : 0;
    this.notify();
  }
  nudgeExplorePos(d: number) { this.setExplorePos(this.explorePos + d); }

  toggle() { if (this.isPlaying) this.stop(); else this.play(); }

  stop() {
    this.isPlaying = false;
    this.token++;
    this.resetPlayback();
    this.audio.stop();
    this.notify();
  }

  /** Play loop on the shared StepSequencer (review C5): one step per beat at an exact
   *  fractional-frame length (tempo read per beat), every pluck on the audio clock.
   *  Triads: the 24 inversions once, then stop. Practice: the CURRENT drill (up + down
   *  once), then the next step — triad → scale → pentatonic of the leading mode, then the
   *  other mode, across every box — and stop after the last. Mirrors Kotlin play(). */
  play() {
    if (this.isPlaying) return;
    const audio = this.audio;
    const sr = audio.sampleRate;
    const beatLen = () => ChordTiming.beatFrames(Math.max(this.bpm, 20), sr);
    this.token++;
    const myToken = this.token;
    const live = () => this.isPlaying && myToken === this.token;
    let source: ScriptSource<SeqAction, CagedCue>;
    if (this.section === "triads") {
      const seq = this.triadSequence();
      source = new ScriptSource<SeqAction, CagedCue>(null, (i) => {
        if (i >= seq.length) return null;
        const { shape } = seq[i];
        const midis = shape.strings.map((st, k) => noteAt(this.tuning, { stringIndex: st, fret: shape.frets[k] }).midi);
        const len = beatLen();
        const sustain = ChordTiming.sustainMillis(len, sr);
        return { lengthFrames: len, events: [(when: number) => { if (live()) audio.playChord(midis, 18, sustain, undefined, 0, when); }], cue: { triad: i } };
      });
    } else if (this.tab === "practice") {
      let drill = Math.min(Math.max(this.stepIndex, 0), this.stepCount - 1);
      let pos = 0;
      let beats: DrillBeat[] | null = null;
      source = new ScriptSource<SeqAction, CagedCue>(null, () => {
        for (;;) {
          const cur: DrillBeat[] = beats ?? this.drillBeats(drill);
          beats = cur;
          if (pos < cur.length) {
            const b = cur[pos++];
            const len = beatLen();
            const dur = b.click ? 30 : ChordTiming.sustainMillis(len, sr, 0.95, 150);
            const step: ScriptStep<SeqAction, CagedCue> = {
              lengthFrames: len,
              events: [(when: number) => {
                if (!live()) return;
                if (b.choke) audio.chokeChords(when);
                audio.playChord([b.midi], 0, dur, undefined, 0, when);
              }],
              cue: { drill, key: b.key },
            };
            return step;
          }
          if (drill >= this.stepCount - 1) return null;
          drill++; pos = 0; beats = null;
        }
      });
    } else {
      return;   // Challenge / Explore have no play loop
    }
    this.isPlaying = true;
    this.notify();
    runActionSequencer(audio, source, {
      playing: live,
      onCue: (c) => {
        if ("triad" in c) this.activeTriad = c.triad;
        else {
          if (this.stepIndex !== c.drill) { this.stepIndex = c.drill; this.activeKey = null; }
          if (c.key !== null) this.activeKey = c.key;
        }
        this.notify();
      },
      onFinished: () => this.stop(),
    });
  }

  // ---- Saved session (see session.ts) ----
  exportSession(): string {
    return Kv.encode({
      section: this.section, tab: this.tab, key: `${this.key}`, bpm: `${this.bpm}`,
      demo: Kv.b(this.audioDemo), exScale: this.exploreScale, exPos: `${this.explorePos}`,
    });
  }
  importSession(raw: string): void {
    const m = Kv.decode(raw);
    if (this.isPlaying) this.stop();
    const section = Kv.oneOf<TrainerSection>(m.get("section"), ["scales", "triads"]);
    if (section !== null) this.section = section;
    const tab = Kv.oneOf<TrainerTab>(m.get("tab"), ["practice", "challenge", "explore"]);
    if (tab !== null) this.tab = tab;
    const key = Kv.int(m.get("key"));
    if (key !== null && key >= 0 && key <= 11) this.key = key as PitchClass;
    const bpm = Kv.int(m.get("bpm"));
    if (bpm !== null) this.bpm = Math.min(Math.max(bpm, 30), 240);
    const demo = Kv.bool(m.get("demo"));
    if (demo !== null) this.audioDemo = demo;
    const exScale = Kv.oneOf<ExploreScale>(m.get("exScale"), ["major", "minor", "pentatonic"]);
    if (exScale !== null) this.exploreScale = exScale;
    const exPos = Kv.int(m.get("exPos"));
    if (exPos !== null) {
      const n = this.explorePositionsList().length;
      this.explorePos = n ? Math.min(Math.max(exPos, 0), n - 1) : 0;
    }
    this.resetPlayback();
    this.notify();
  }
}
