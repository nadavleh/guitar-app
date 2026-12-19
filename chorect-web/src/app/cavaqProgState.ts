// State + looper for the cavaquinho Progressions screen. Mirror of
// app/.../CavaqProgState.kt. Plays a functional CavaqSequence (e.g. the
// quadradinho I VI7 ii V7) in a chosen key on a bar loop, and exposes voice-led
// chord shapes across the neck: the FIRST chord's voicing is picked by
// positionIndex (a neck-region scroller), every later chord is the least-motion
// voicing path over the whole loop (bestPath) — so scrolling the position
// moves the whole sequence up/down the neck coherently.
//
// Coroutine + delay() become an async loop guarded by a per-run token, matching
// earTrainingState's looper.

import {
  Tuning, PitchClass, ChordShape, ResolvedChord, resolveNamed, spellPc, CavaqSequence, CAVAQ_SEQUENCES, cavaqSequenceById, CavaqForm, cavaqFormsFor, QUALITIES, pcOf,
  ChordTiming, ScriptSource,
  cavaqProgPositionCount, cavaqProgShapes, cavaqProgPinned, cavaqSequenceLabels, CavaqSheet, cavaqSheetSlotLyrics, encodeCavaqProgSession, decodeCavaqProgSession, cavaqProgClampPosition,
} from "../theory";
import { WebAudioEngine, Timbre } from "../audio";
import { runActionSequencer, SeqAction } from "./sequencerDriver";

const DISPLAY_FRETS = 14;

export interface CavaqProgDeps {
  audio: WebAudioEngine;
  tuningProvider: () => Tuning;
  sustainProvider: () => number;
  strumProvider: () => number;
  timbreProvider: () => Timbre;
  onChange: () => void;
  /** Device-only lyrics of a song sheet ("artist|title" → pasted text); default localStorage. */
  lyricsStore?: { get(song: string): string; set(song: string, text: string): void };
}

/** Pasted sheet lyrics live only in this browser's localStorage — never in the repo or site. */
const localLyricsStore = {
  get(song: string): string {
    try { return localStorage.getItem(`chorect.sheetLyrics:${song}`) ?? ""; } catch { return ""; }
  },
  set(song: string, text: string): void {
    try { localStorage.setItem(`chorect.sheetLyrics:${song}`, text); } catch { /* private mode / quota */ }
  },
};

export class CavaqProgState {
  sequenceId = CAVAQ_SEQUENCES[0].id;
  /** Tonic the sequence is transposed to (starts in G — the common cavaquinho key). */
  key: PitchClass = 7;
  /** Net semitones transposed from C (for the counter display). */
  transpose = 0;
  bpm = 100;
  /** Which starting voicing of the first chord (neck region) drives voice-leading. */
  positionIndex = 0;
  isPlaying = false;
  currentBar = -1;
  /** The shape currently sounding (or previewed) — drives the follow-along fretboard. */
  currentShape: ChordShape | null = null;

  private loopToken = 0;

  constructor(private deps: CavaqProgDeps) {
    this.resetPreview();
  }

  private notify() { this.deps.onChange(); }

  /** The tuning this screen actually plays on — always a cavaquinho one, whatever
   *  the global instrument setting says. The neck must be drawn from THIS, not
   *  appState.liveTuning, or a 6-string guitar neck gets 4-string voicings. */
  get tuning(): Tuning {
    return this.deps.tuningProvider();
  }

  get sequence(): CavaqSequence {
    return cavaqSequenceById(this.sequenceId) ?? CAVAQ_SEQUENCES[0];
  }

  /** The sequence realised in the current key. */
  get resolved(): ResolvedChord[] {
    return resolveNamed(this.sequence.prog, this.key);
  }

  /** Chord names per bar, slash basses included ("Am/E"). */
  get labels(): string[] { return cavaqSequenceLabels(this.sequence, this.key); }

  /** The song's own grips (a sequence taught from a song sheet), or null. */
  private pinned(): (ChordShape | null)[] | null {
    return cavaqProgPinned(this.sequence, this.key, this.deps.tuningProvider(), DISPLAY_FRETS);
  }

  /** True when the sequence plays the song's own grips (no position choice). */
  get usesSongGrips(): boolean { return this.pinned() !== null; }

  /** How many neck-region positions the current sequence offers (>= 1 when playable). */
  get positionCount(): number {
    return this.usesSongGrips ? 1 : cavaqProgPositionCount(this.resolved, this.deps.tuningProvider(), DISPLAY_FRETS);
  }

  // ---- Song sheet (chords over lyrics) ----

  /** The current sequence's song sheet, or null. */
  get sheet(): CavaqSheet | null { return this.sequence.sheet ?? null; }
  private sheetSong(s: CavaqSheet): string { return `${s.artist}|${s.title}`; }
  private get lyrics() { return this.deps.lyricsStore ?? localLyricsStore; }

  /** The pasted lyric text of the current sheet's song ("" = none yet). */
  get lyricsText(): string { const s = this.sheet; return s ? this.lyrics.get(this.sheetSong(s)) : ""; }

  /** The pasted lyric line under each lyric slot of the sheet (see cavaqSheetSlotLyrics). */
  get slotLyrics(): (string | null)[] {
    const s = this.sheet;
    return s ? cavaqSheetSlotLyrics(s, this.labels, this.lyricsText) : [];
  }

  saveLyrics(text: string) {
    const s = this.sheet;
    if (!s) return;
    this.lyrics.set(this.sheetSong(s), text);
    this.notify();
  }

  /** Voice-led shapes for the whole sequence, from the chosen positionIndex. Entries
   *  are null for any (rare) chord with no playable cavaquinho voicing. The whole loop is
   *  solved at once (bestPath, Viterbi): bar 0 is the chosen position, the wrap-around
   *  back to it is charged, and a chord that comes back keeps its first grip unless voice
   *  leading clearly wants another. Pure logic: cavaqProgShapes (theory). Mirror of Kotlin. */
  shapes(): (ChordShape | null)[] {
    return cavaqProgShapes(this.resolved, this.deps.tuningProvider(), this.positionIndex, DISPLAY_FRETS, this.pinned());
  }

  /** Scroll to the previous/next sequence in the list (wraps around). */
  stepSequence(delta: number) {
    const all = CAVAQ_SEQUENCES;
    const i = Math.max(0, all.findIndex((s) => s.id === this.sequenceId));
    this.setSequence(all[(((i + delta) % all.length) + all.length) % all.length].id);
  }

  setSequence(id: string) {
    if (id === this.sequenceId) return;
    this.sequenceId = id;
    this.positionIndex = 0;
    const dk = this.sequence.defaultKey;
    if (dk !== undefined) this.chooseKey(dk);
    this.resetPreview();
    this.notify();
  }

  chooseKey(pc: PitchClass) {
    this.transpose += (((pc - this.key) % 12) + 12) % 12;
    this.key = pc;
    this.resetPreview();
    this.notify();
  }

  shiftKey(semitones: number) {
    this.key = ((((this.key + semitones) % 12) + 12) % 12) as PitchClass;
    this.transpose += semitones;
    this.resetPreview();
    this.notify();
  }

  setPosition(i: number) {
    this.positionIndex = Math.min(Math.max(i, 0), this.positionCount - 1);
    this.resetPreview();
    this.notify();
  }

  nudgePosition(delta: number) { this.setPosition(this.positionIndex + delta); }

  changeBpm(v: number) { this.bpm = Math.min(Math.max(Math.round(v), 30), 240); this.notify(); }

  /** Refresh the idle fretboard preview (first chord's chosen shape) when not looping. */
  private resetPreview() {
    if (!this.isPlaying) {
      this.currentBar = -1;
      this.currentShape = this.shapes()[0] ?? null;
    }
  }

  toggle() { if (this.isPlaying) this.stop(); else this.play(); }

  play() {
    if (this.isPlaying) return;
    this.isPlaying = true;
    this.loopToken++;
    const token = this.loopToken;
    this.notify();
    // On the shared StepSequencer (review C5): one strum (one beat) per chord — a whole
    // 4/4 bar each was far too slow to hear the progression as a whole — at an exact
    // fractional-frame beat (tempo read per chord), each strum on the audio clock.
    const audio = this.deps.audio;
    const sr = audio.sampleRate;
    const live = () => this.isPlaying && token === this.loopToken;
    const source = new ScriptSource<SeqAction, number>(null, (index) => {
      const shs = this.shapes();
      if (shs.length === 0) return null;
      const i = index % shs.length;
      const len = ChordTiming.beatFrames(Math.max(this.bpm, 10), sr);
      const sustain = ChordTiming.sustainMillis(len, sr);
      const sh = shs[i];
      const midis = sh ? sh.midis : [];
      return {
        lengthFrames: len,
        events: [(when: number) => {
          if (live() && midis.length) {
            audio.chokeChords(when);   // one bar's chord must not ring into the next
            audio.playChord(midis, this.deps.strumProvider(), sustain, this.deps.timbreProvider(), 0, when);
          }
        }],
        cue: i,
      };
    });
    runActionSequencer(audio, source, {
      playing: live,
      onCue: (i) => { this.currentBar = i; this.currentShape = this.shapes()[i] ?? null; this.notify(); },
      onFinished: () => this.stop(),
    });
  }

  stop() {
    this.stopForms();
    this.isPlaying = false;
    this.loopToken++;
    this.currentBar = -1;
    this.deps.audio.stop();
    this.currentShape = this.shapes()[0] ?? null;
    this.notify();
  }

  /** Play a single bar's chord once (tapping a chord chip to hear it). */
  playBar(i: number) {
    const sh = this.shapes()[i];
    if (!sh) return;
    this.currentBar = i;
    this.currentShape = sh;
    const midis = sh.midis;
    if (midis.length) {
      this.deps.audio.chokeChords();
      this.deps.audio.playChord(midis, this.deps.strumProvider(), this.deps.sustainProvider(), this.deps.timbreProvider());
    }
    this.notify();
  }

  /** Label like "C" / "Ab" for the current key. */
  keyLabel(): string { return spellPc(this.key); }

  // ---------- Shapes tab: the cavaquinho's movable forms of one chord ----------

  /** Which tab is showing: the sequence looper, or the chord-forms view. */
  showShapes = false;
  formRoot: PitchClass = 0;
  formQuality = "";
  /** Per form index, which grip is shown: 0 = the main form, k = its k-th branch-out. */
  formPick = new Map<number, number>();
  /** The form index currently sounding (Play all / last tapped), -1 = none. */
  formPlaying = -1;
  private formsCache: { sig: string; forms: CavaqForm[] } | null = null;
  private formsToken = 0;

  /** True while "Play all" is stepping through the forms. */
  formsRunning = false;

  setShowShapes(v: boolean) { if (v) this.stop(); else this.stopForms(); this.showShapes = v; this.notify(); }

  /** Cancel a running "Play all" (stop, tab switch, new root/quality, leaving the screen). */
  private stopForms() {
    this.formsToken++;
    this.formsRunning = false;
    this.formPlaying = -1;
  }

  forms(): CavaqForm[] {
    const t = this.deps.tuningProvider();
    const sig = `${this.formRoot}|${this.formQuality}|${t.openStrings.map((o) => o.midi).join(",")}`;
    if (this.formsCache && this.formsCache.sig === sig) return this.formsCache.forms;
    const q = QUALITIES.get(this.formQuality);
    if (!q) return [];
    const forms = cavaqFormsFor(this.formRoot, q, t, DISPLAY_FRETS);
    this.formsCache = { sig, forms };
    return forms;
  }

  chooseFormRoot(pc: PitchClass) { this.stopForms(); this.formRoot = pc; this.formPick = new Map(); this.notify(); }
  chooseFormQuality(sym: string) { this.stopForms(); this.formQuality = sym; this.formPick = new Map(); this.notify(); }
  shiftFormRoot(d: number) { this.chooseFormRoot(pcOf(this.formRoot + d)); }

  /** The grip shown for form i (main or the picked branch-out). */
  formShape(i: number): ChordShape | null {
    const f = this.forms()[i];
    if (!f) return null;
    const k = this.formPick.get(i) ?? 0;
    return k === 0 ? f.shape : f.branches[k - 1] ?? f.shape;
  }

  /** Show (and sound) grip k of form i: 0 = main, k ≥ 1 = branch-out k. */
  pickForm(i: number, k: number) {
    this.formPick = new Map(this.formPick).set(i, k);
    this.playForm(i);
  }

  playForm(i: number) {
    const sh = this.formShape(i);
    if (!sh) return;
    this.formPlaying = i;
    this.playFormAt(sh);
    this.notify();
  }

  private playFormAt(sh: ChordShape, when?: number) {
    this.deps.audio.chokeChords(when);
    this.deps.audio.playChord(sh.midis, this.deps.strumProvider(), this.deps.sustainProvider(), this.deps.timbreProvider(), 0, when);
  }

  /** Strum each form in turn, up the neck, two beats apart at the screen tempo (exact,
   *  on the audio clock — C5), then stop. */
  playAllForms() {
    const token = ++this.formsToken;
    this.formsRunning = true;
    const audio = this.deps.audio;
    const sr = audio.sampleRate;
    const n = this.forms().length;
    const live = () => token === this.formsToken;
    const source = new ScriptSource<SeqAction, number>(-1, (i) => {
      if (i >= n) return null;
      const sh = this.formShape(i);
      return {
        lengthFrames: ChordTiming.barFrames(Math.max(this.bpm, 10), sr, 2),
        events: [(when: number) => { if (live() && sh) this.playFormAt(sh, when); }],
        cue: i,
      };
    });
    runActionSequencer(audio, source, {
      playing: live,
      onCue: (i) => {
        if (i < 0) { this.formsRunning = false; this.formPlaying = -1; }
        else this.formPlaying = i;
        this.notify();
      },
    });
  }

  // ---- Saved session (see session.ts) ----
  exportSession(): string {
    return encodeCavaqProgSession({
      sequenceId: this.sequenceId, key: this.key, transpose: this.transpose, bpm: this.bpm,
      position: this.positionIndex, formRoot: this.formRoot, formQuality: this.formQuality,
    });
  }
  /** Restore exportSession() output (validation/clamping: decodeCavaqProgSession). */
  importSession(raw: string): void {
    const p = decodeCavaqProgSession(raw);
    if (this.isPlaying) this.stop();
    this.stopForms();
    if (p.sequenceId !== null) this.sequenceId = p.sequenceId;
    if (p.key !== null) this.key = p.key as PitchClass;
    if (p.transpose !== null) this.transpose = p.transpose;
    if (p.bpm !== null) this.bpm = p.bpm;
    if (p.position !== null) this.positionIndex = cavaqProgClampPosition(p.position, this.positionCount);
    if (p.formRoot !== null) this.formRoot = p.formRoot as PitchClass;
    if (p.formQuality !== null) this.formQuality = p.formQuality;
    this.formPick = new Map();
    this.resetPreview();
    this.notify();
  }
}
