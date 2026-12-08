// State + looper for the cavaquinho Progressions screen. Mirror of
// app/.../CavaqProgState.kt. Plays a functional CavaqSequence (e.g. the
// quadradinho I VI7 ii V7) in a chosen key on a bar loop, and exposes voice-led
// chord shapes across the neck: the FIRST chord's voicing is picked by
// positionIndex (a neck-region scroller), every later chord is the least-motion
// voicing from the previous one (pickMinMovement) — so scrolling the position
// moves the whole sequence up/down the neck coherently.
//
// Coroutine + delay() become an async loop guarded by a per-run token, matching
// earTrainingState's looper.

import {
  Tuning, PitchClass, ChordShape, ChordShapeGenerator, ChordQuality,
  ResolvedChord, resolveNamed, parseChord, spellPc, stringCount, cavaquinhoVoicingPool,
  CavaqSequence, CAVAQ_SEQUENCES, cavaqSequenceById, pickMinMovement, movementCost,
  CavaqForm, cavaqFormsFor, cavaqDropOpenStringCopies, QUALITIES, pcOf,
} from "../theory";
import { WebAudioEngine, Timbre } from "../audio";
import { Kv } from "./session";

const DISPLAY_FRETS = 14;
const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

export interface CavaqProgDeps {
  audio: WebAudioEngine;
  tuningProvider: () => Tuning;
  sustainProvider: () => number;
  strumProvider: () => number;
  timbreProvider: () => Timbre;
  onChange: () => void;
}

/** How much more movement (movementCost units) a repeated chord's earlier grip may cost
 *  than the smoothest grip and still be reused. Mirror of Kotlin REPEAT_GRIP_SLACK. */
const REPEAT_GRIP_SLACK = 2;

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
  private gen = new ChordShapeGenerator();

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

  private minFret(sh: ChordShape): number {
    const fs = sh.frets.filter((f): f is number => f !== null);
    return fs.length ? Math.min(...fs) : 0;
  }

  /** All candidate voicings for a chord. On the 4-string cavaquinho this is the
   *  comprehensive pool (complete + rootless + no-5th shell) so the voice-leader
   *  can pick smooth rootless/shell grips; other tunings use the CAGED generator. */
  private voicings(root: PitchClass, q: ChordQuality, tuning: Tuning): ChordShape[] {
    return stringCount(tuning) === 4
      ? cavaquinhoVoicingPool(root, q, tuning, DISPLAY_FRETS)
      : this.gen.shapesFor(root, q, tuning, DISPLAY_FRETS);
  }

  /** Candidate starting voicings for the first chord, sorted low → high. */
  private firstShapes(): ChordShape[] {
    const first = this.resolved[0];
    if (!first) return [];
    const parsed = parseChord(first.symbol);
    if (!parsed) return [];
    const [root, q] = parsed;
    // An open-string copy of another grip (Dm 0 2 3 3 vs 3 2 3 3) is not a new position.
    return cavaqDropOpenStringCopies(this.voicings(root, q, this.deps.tuningProvider())
      .slice()
      .sort((a, b) => this.minFret(a) - this.minFret(b)));
  }

  /** How many neck-region positions the current sequence offers (>= 1 when playable). */
  get positionCount(): number {
    return Math.max(this.firstShapes().length, 1);
  }

  /** Voice-led shapes for the whole sequence, from the chosen positionIndex. Entries
   *  are null for any (rare) chord with no playable cavaquinho voicing. */
  shapes(): (ChordShape | null)[] {
    const tuning = this.deps.tuningProvider();
    const starts = this.firstShapes();
    let prev: ChordShape | null = null;
    // A chord that comes back (the first and last C, a second Dm) keeps the grip it had
    // the first time — no needless shape change between repeats. Mirror of Kotlin.
    const firstGrip = new Map<string, ChordShape>();
    return this.resolved.map((rc, i) => {
      const parsed = parseChord(rc.symbol);
      if (!parsed) return null;
      const [root, q] = parsed;
      let chosen: ChordShape | null;
      // …unless real voice leading wants another grip: reuse only while the old grip moves
      // at most REPEAT_GRIP_SLACK more than the smoothest candidate would.
      let again = firstGrip.get(rc.symbol);
      if (again && prev) {
        const shs = this.voicings(root, q, tuning);
        if (shs.length) {
          const best = movementCost(prev, shs[pickMinMovement(prev, shs)]);
          if (movementCost(prev, again) > best + REPEAT_GRIP_SLACK) again = undefined;
        }
      }
      if (again) {
        chosen = again;
      } else if (i === 0) {
        chosen = starts.length === 0 ? null : starts[Math.min(Math.max(this.positionIndex, 0), starts.length - 1)];
      } else {
        const shs = this.voicings(root, q, tuning);
        if (shs.length === 0) chosen = null;
        else if (prev === null) chosen = shs.slice().sort((a, b) => this.minFret(a) - this.minFret(b))[0];
        else chosen = shs[pickMinMovement(prev, shs)];
      }
      if (chosen !== null) { prev = chosen; if (!firstGrip.has(rc.symbol)) firstGrip.set(rc.symbol, chosen); }
      return chosen;
    });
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
    void (async () => {
      while (this.isPlaying && token === this.loopToken) {
        const shs = this.shapes();
        for (let i = 0; i < shs.length; i++) {
          if (!this.isPlaying || token !== this.loopToken) break;
          // One strum (one beat) per chord — a whole 4/4 bar each was far too
          // slow to hear the progression as a whole. Tempo is read live.
          const beatMs = 60000 / Math.max(this.bpm, 10);
          const sustain = Math.max(Math.floor(beatMs * 0.9), 200);
          this.currentBar = i;
          const sh = shs[i];
          this.currentShape = sh;
          const midis = sh ? sh.midis : [];
          if (midis.length) {
            this.deps.audio.chokeChords();   // one bar's chord must not ring into the next
            this.deps.audio.playChord(midis, this.deps.strumProvider(), sustain, this.deps.timbreProvider());
          }
          this.notify();
          await sleep(beatMs);
        }
      }
    })();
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
    const midis = sh.midis;
    this.deps.audio.chokeChords();
    this.deps.audio.playChord(midis, this.deps.strumProvider(), this.deps.sustainProvider(), this.deps.timbreProvider());
    this.notify();
  }

  /** Strum each form in turn, up the neck (two beats each at the screen tempo). */
  playAllForms() {
    const token = ++this.formsToken;
    this.formsRunning = true;
    void (async () => {
      const n = this.forms().length;
      for (let i = 0; i < n; i++) {
        if (token !== this.formsToken) return;
        this.playForm(i);
        await sleep((60_000 / Math.max(this.bpm, 10)) * 2);
      }
      if (token === this.formsToken) { this.formsRunning = false; this.formPlaying = -1; this.notify(); }
    })();
  }

  // ---- Saved session (see session.ts) ----
  exportSession(): string {
    return Kv.encode({
      seq: this.sequenceId, key: `${this.key}`, transpose: `${this.transpose}`, bpm: `${this.bpm}`,
      pos: `${this.positionIndex}`, formRoot: `${this.formRoot}`, formQ: this.formQuality,
    });
  }
  importSession(raw: string): void {
    const m = Kv.decode(raw);
    if (this.isPlaying) this.stop();
    this.stopForms();
    const seq = m.get("seq");
    if (seq !== undefined && cavaqSequenceById(seq)) this.sequenceId = seq;
    const key = Kv.int(m.get("key"));
    if (key !== null && key >= 0 && key <= 11) this.key = key as PitchClass;
    const transpose = Kv.int(m.get("transpose"));
    if (transpose !== null) this.transpose = transpose;
    const bpm = Kv.int(m.get("bpm"));
    if (bpm !== null) this.bpm = Math.min(Math.max(bpm, 30), 240);
    const pos = Kv.int(m.get("pos"));
    if (pos !== null) this.positionIndex = Math.min(Math.max(pos, 0), this.positionCount - 1);
    const formRoot = Kv.int(m.get("formRoot"));
    if (formRoot !== null && formRoot >= 0 && formRoot <= 11) this.formRoot = formRoot as PitchClass;
    const formQ = m.get("formQ");
    if (formQ !== undefined && (formQ === "" || QUALITIES.has(formQ))) this.formQuality = formQ;
    this.formPick = new Map();
    this.resetPreview();
    this.notify();
  }
}
