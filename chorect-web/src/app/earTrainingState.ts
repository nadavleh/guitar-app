// State + scheduler for Ear Training, ported from app/.../EarTrainingState.kt.
//
// Kotlin coroutines + delay() become async functions guarded by per-job tokens: a
// running sequence bails as soon as its token is superseded (a new job started) or
// stopped, which replaces structured-concurrency cancellation.

import {
  BarConfusion, TroubleItem, barConfusionsOf, troubleMoveWeights, troubleCandidates, buildTroubleList, pickTroubleItem,
  Tuning, PitchClass, ChordShape, ChordShapeGenerator, VoicingStyle, eShapeOrFirst,
  parseChord, QUALITIES, spellPc,
  TrainingMode, ChordTypeLevel, Progression, ResolvedChord, NamedProgression,
  EarTrainingDegrees, degreeRoot, degreeRefMidi, resolve as resolveDegree, resolveProgression, resolveProgressionMixed,
  randomProgression, ProgFocus, CarMode, randomAdvanced, randomAdvanced2, randomSus, randomCircleOfFifths, resolveNamed,
  MINOR_DOMINANT, keyAccidental, romanModeTag, romanIsModeAmbiguous, progressionKey, progressionFromKey,
  MissedTake, encodeMissedTake, majorRelativeDegree, openingRelativeLabel, circleRun as findCircleRun, CircleRun,
  SongExample, songsForDiatonic, songsForHarmonicMinor, songsForAdvanced, songsForCircleWindow, importedSongsForDiatonic, CIRCLE_WINDOWS, namedRomanLine,
  N2cChallenge, randomN2c, n2cAnswerLabel, n2cChordSymbol, n2cTestNote, inversionMidis, bestPath, CagedShape, defaultRng,
  ChordTiming, ScriptSource, ScriptStep, CarSchedule, CarStep,
  IntervalDirection, INTERVAL_CHOICES, intervalTargetMidi, IntervalChoice, IntervalSource,
  melodyNotes, melodyNotesAnchored, INTERVAL_EIGHTH_MS,
  INTERVAL_DEFAULT_STEPS, intervalScaleSteps,
  EAR_RUN_TOTAL, EarRuns, ProgRun, IntervalRun, ScoreRun, encodeEarRuns, decodeEarRuns, scoreRunResumeIndex, intervalStepAnswerSet, intervalStepMode, intervalChoiceFor,
  randomOtherKey, IntervalMiss, intervalMissStats,
  QuizBarGrader, quizNeedsExt, quizCombinedMode, quizBarIsDominant, quizDominantInPlay, quizExtOptions,
  quizExtOptionsForDegree, quizCorrectExtLabel, quizScore, quizShouldRecordMiss, quizCanMarkWrong,
  quizKeyboardKeys, quizKeyboardAnswer, quizFreshQuestionMode, quizQuestionKey, quizPickDrillProgression, quizDrawFresh, quizFreshQuestionCost,
  quizMissedTake, quizDrillTake, quizDrillTonic, quizDrillResolve, quizDrillBarMidis, quizInversionCountOf,
  quizNextDrillInversion, quizClampDrillInversion, QuizIntervalQuestion, quizIntervalScore,
  quizIntervalMissToRecord, quizIntervalTonicMidi, quizIntervalActiveSteps, quizDrawInterval,
  quizFlavorQualityOptions, quizDrawFlavor, quizFlavorGuessCorrect, quizInvCount, quizDrawInversion,
  quizInversionGuessCorrect, quizDrawAugDim, quizAugDimFamily, quizQualityMidis, quizN2cAnswerOptions,
  quizNearestMidiAboveChord, quizPushHistory,
  EAR_SETTING_BOOL_KEYS, encodeEarSettings, decodeEarSettings,
} from "../theory";
import { WebAudioEngine, Timbres, renderCueBeep, ChordGains } from "../audio";
import { runActionSequencer, SeqAction } from "./sequencerDriver";

const DISPLAY_FRETS = 14;
const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

// Always-on subtle bass-string emphasis for ear-training chords (independent of the
// earBoostTonic root-emphasis toggle): the lowest note of a voicing is ~40% louder,
// tapering to none at the top, so chords sit on a fuller low end.
const EAR_BASS_BOOST = 0.4;
/** The boosted tonic's level: a lone note at this synth amplitude (was a separate playNote). */
const EAR_TONIC_AMP = 0.95;

/** Interval-trainer note length (ms) — short so the two pitches stay distinct. */
const INTERVAL_NOTE_MS = 600;

export enum EarSubMode { Progression = "Progression", Note2Chord = "Note2Chord", Flavor = "Flavor", Inversions = "Inversions", AugDim = "AugDim", Intervals = "Intervals", Drill = "Drill", Workout = "Workout" }
export enum EarMode { Practice = "Practice", Challenge = "Challenge", Car = "Car" }

/** Where a Car-mode exercise is: Idle (nothing running), Beeps (lead-in), Playing
 *  (a round is sounding), Between (finished, awaiting replay / auto-advance). */
export enum CarPhase { Idle = "Idle", Beeps = "Beeps", Playing = "Playing", Between = "Between" }

export interface EarDeps {
  audio: WebAudioEngine;
  tuningProvider: () => Tuning;
  sustainProvider: () => number;
  strumProvider: () => number;
  onChange: () => void;
  onProgressionChallengeComplete: (score: number, total: number, durationMs: number) => void;
  /** Fires when any OTHER challenge completes (kind = inversions/augdim/flavor/intervals/note2chord). */
  onChallengeComplete?: (kind: string, score: number, total: number, durationMs: number) => void;
  /** Fires once per wrongly-answered progression when a Progression Challenge ends. */
  onProgressionMistake?: (progKey: string) => void;
  /** Snapshot of the tracked mistake counts (progressionKey → times missed) — the pool
   *  the "Drill list" challenge source draws from. */
  progressionMistakesProvider?: () => Record<string, number>;
  /** Fires with the same progKey as onProgressionMistake, carrying the rendition the user
   *  actually heard (an encoded MissedTake) so the drill can replay the exact key +
   *  octaves rather than re-voicing from scratch. */
  onProgressionMistakeTake?: (progKey: string, encoded: string) => void;
  /** The stored take for a progKey, or null when none was recorded (the drill then falls
   *  back to generating a voicing, as it did before takes existed). */
  progressionMistakeTakeProvider?: (progKey: string) => string | null;
  /** Fires once per wrongly-answered interval question (on Next / finish / quit), with the
   *  exact rendition heard — saved on the device for the misses list. */
  onIntervalMiss?: (m: IntervalMiss) => void;
  /** Snapshot of every saved interval miss — the pool the "Only my misses" draw uses. */
  intervalMissesProvider?: () => IntervalMiss[];
  /** Fires with the wrong bars of a question counted as a miss (the trouble drill's evidence). */
  onBarConfusions?: (list: BarConfusion[]) => void;
  /** Snapshot of every saved wrong bar. */
  barConfusionsProvider?: () => BarConfusion[];
  /** Speaks a car-mode chord label aloud at a 0..1 volume (see speech.ts); an EMPTY
   *  string means "stop talking now". Injected rather than imported so this class stays
   *  testable and mirrors Android, where the Activity owns the TextToSpeech engine. */
  speak?: (text: string, volume: number) => void;
}

/** Where Progression Challenge questions come from: the generator settings (normal), or
 *  strictly the progressions tracked in the Drill tab, weighted most-missed-first. */
/** Where challenge questions come from: the generator, the Drill list, or the trouble list. */
export type ChallengeSource = "generator" | "drill" | "trouble";

/** One challenge question: the generated progression + the user's saved guesses. */
interface QState {
  key: PitchClass;
  mode: TrainingMode;
  prog: Progression;
  resolved: ResolvedChord[];
  guessDeg: (number | null)[];
  guessExt: (string | null)[];
  guessLabel: (string | null)[];
  guessDom: boolean[];
}

export class EarTrainingState {
  private rng = defaultRng;

  // voicing / variety
  earShellVoicing = true;   // shell voicings (root + 3rd + 7th) are the default for now
  earMixAll = false;
  // Include the harmonic-minor progressions (major V / V7 → i) in the minor pool + library.
  earHarmonicMinor = true;

  /** Voice-led shapes for the CURRENT progression, one per bar — built once when the
   *  progression changes so the loop AND every slot/chord button sound the identical
   *  voicing. Rebuilt via [buildProgShapes]. */
  private progShapes: (ChordShape | null)[] = [];
  private progShapesSig = "";

  progSubMode = EarSubMode.Intervals;   // opens on the descending major+minor interval challenge
  earMode = EarMode.Challenge;   // opens in Challenge by default

  includeMajor = true;
  includeMinor = true;
  chordTypeLevel = ChordTypeLevel.Sevenths;
  fixedKey: PitchClass | null = null;
  progBpm = 140;

  progKey: PitchClass = 0;
  progMode = TrainingMode.Major;
  progProgression: Progression | null = null;
  progResolved: ResolvedChord[] = [];
  /** Net semitones transposed from the generated key (reset on a fresh draw). */
  progTranspose = 0;
  progBarRevealed = new Set<number>();
  keyRevealed = false;
  modeRevealed = false;
  isLooping = false;
  currentBar = 0;
  progressionCount = 0;
  hasGenerated = false;

  showFretboard = false;

  /** Boost the ROOT of each ear-training chord: it is played separately and louder
   *  than the other voices, so the bass note stands out of the strum. */
  earBoostTonic = false;
  currentPlayingShape: ChordShape | null = null;
  lastShownShape: ChordShape | null = null;

  private loopToken = 0;
  private cadenceToken = 0;

  /** Per-kind challenge start time → duration in the recorded stats. */
  private kindChallengeStart = new Map<string, number>();
  /** Time spent on each running challenge up to its last Next — what is saved, so the time
   *  the app was closed does not count. Set on question changes only, never ticking. */
  private kindElapsed = new Map<string, number>();
  private markChallengeStart(kind: string, elapsedMs = 0) {
    this.kindChallengeStart.set(kind, Date.now() - elapsedMs);
    this.kindElapsed.set(kind, elapsedMs);
  }
  private markElapsed(kind: string) {
    const started = this.kindChallengeStart.get(kind);
    if (started !== undefined) this.kindElapsed.set(kind, Date.now() - started);
  }
  private reportChallengeDone(kind: string, score: number, total: number) {
    const started = this.kindChallengeStart.get(kind) ?? Date.now();
    this.kindChallengeStart.delete(kind);
    this.deps.onChallengeComplete?.(kind, score, total, Date.now() - started);
  }

  constructor(private deps: EarDeps) {
    // The bool-settings table must list the codec's keys in order (restore order).
    if (this.settingBools.map(([k]) => k).join(",") !== EAR_SETTING_BOOL_KEYS.join(",")) throw new Error("ear setting keys out of sync");
    // Pre-seed a Note2Chord challenge so the UI never has to mutate during render.
    this.n2cChallenge = randomN2c(this.rng);
  }

  private notify() { this.deps.onChange(); }

  /** Voicing pick usable mid-challenge: 0 Standard, 1 Shell, 2 Mix all. Standard / Shell
   *  re-voice the current progression at once (same chords, so the answers stay valid).
   *  Mix also randomizes chord types, so during a challenge it applies from the next
   *  question; outside one it re-resolves the current progression too.
   *  Mirror of Kotlin setEarVoicing. */
  setEarVoicing(choice: number) {
    if (choice === 0) { this.earShellVoicing = false; this.earMixAll = false; }
    else if (choice === 1) { this.earShellVoicing = true; this.earMixAll = false; }
    else {
      this.earMixAll = true;
      if (!this.challengeActive) this.reresolveCurrent();
    }
    this.ensureProgShapes();
    this.notify();
  }

  private earStyle(): VoicingStyle {
    if (this.earMixAll) return this.rng.bool() ? VoicingStyle.Shell : VoicingStyle.Standard;
    return this.earShellVoicing ? VoicingStyle.Shell : VoicingStyle.Standard;
  }

  private gen(style: VoicingStyle): ChordShapeGenerator {
    return new ChordShapeGenerator(4, true, 3, style);
  }

  switchTab(sub: EarSubMode) {
    this.progSubMode = sub;
    // Progressions and Intervals land on the scored Challenge; every other tab on Practice.
    this.earMode = sub === EarSubMode.Progression || sub === EarSubMode.Intervals ? EarMode.Challenge : EarMode.Practice;
    this.stopLoop();
    this.stopDrill();
    this.libraryStop();   // Workout's "Hear the loop" must not play on over other tabs
    this.notify();
  }

  setEarMode(m: EarMode) { this.earMode = m; this.notify(); }

  // ---------- Progression trainer ----------

  // ← Previous history (practice only): each "Next" pushes the outgoing progression
  // so ← Prev can bring it back (reveals reset — it returns as a fresh quiz).
  // Challenge questions are NOT recorded (the challenge has its own per-question Prev).
  private diatonicHistory: { prog: Progression; key: PitchClass; mode: TrainingMode; resolved: ResolvedChord[] }[] = [];
  get canGoPrevProgression(): boolean { return this.diatonicHistory.length > 0; }

  /** Restore the previously generated diatonic practice progression. */
  previousProgression() {
    const snap = this.diatonicHistory.pop();
    if (!snap) return;
    this.progKey = snap.key;
    this.progMode = snap.mode;
    this.progProgression = snap.prog;
    this.progResolved = snap.resolved;
    this.progTranspose = 0;
    this.progBarRevealed = new Set();
    this.keyRevealed = false;
    this.modeRevealed = false;
    this.currentBar = 0;
    if (this.isLooping) { this.stopLoop(); this.startLoop(); }
    this.notify();
  }

  nextProgression() {
    // Record the outgoing progression for ← Prev (practice only; cap the stack).
    if (this.earMode === EarMode.Practice && this.progProgression) {
      this.diatonicHistory.push({
        prog: this.progProgression, key: this.progKey, mode: this.progMode, resolved: this.progResolved,
      });
      while (this.diatonicHistory.length > 20) this.diatonicHistory.shift();
    }
    // Never the progression just heard, and as few of its chords as possible.
    const prevResolved = this.progResolved;
    const used = new Set(this.progProgression ? [progressionKey(this.progProgression)] : []);
    const q = quizDrawFresh(() => this.generatedQuestion(), (c) => quizFreshQuestionCost(c.prog, c.resolved, used, prevResolved));
    this.progKey = q.key;
    this.progMode = q.mode;
    this.progProgression = q.prog;
    this.progResolved = q.resolved;
    this.progTranspose = 0;
    this.progBarRevealed = new Set();
    this.keyRevealed = false;
    this.modeRevealed = false;
    this.currentBar = 0;
    this.hasGenerated = true;
    if (this.progSubMode === EarSubMode.Progression) this.progressionCount++;
    if (this.isLooping) { this.stopLoop(); this.startLoop(); }
    this.notify();
  }

  private resolveCurrent(prog: Progression, key: PitchClass): ResolvedChord[] {
    if (this.earMixAll) return resolveProgressionMixed(prog, key, this.rng);
    return resolveProgression(prog, key, this.chordTypeLevel, this.rng);
  }

  reresolveCurrent() {
    if (!this.progProgression) return;
    this.progResolved = this.resolveCurrent(this.progProgression, this.progKey);
    this.notify();
  }

  /** Transpose the current Progressions-practice progression by n semitones:
   *  shift the key and every chord's root, keeping the same chords/qualities and
   *  Roman degrees (no re-randomization). Works for diatonic and advanced alike. */
  transposeProgression(n: number) {
    if (this.progResolved.length === 0) return;
    this.progTranspose += n;
    const pc = (v: number) => (((v + n) % 12) + 12) % 12;
    this.progKey = pc(this.progKey);
    this.progResolved = this.progResolved.map((rc) => {
      const parsed = parseChord(rc.symbol);
      if (!parsed) return rc;
      const [root, q] = parsed;
      const newRoot = pc(root);
      return { symbol: spellPc(newRoot, keyAccidental(this.progKey, this.progMode)) + q.symbol, romanLabel: rc.romanLabel, root: newRoot };
    });
    if (this.isLooping) { this.stopLoop(); this.startLoop(); }
    this.notify();
  }

  /** (Re)build the per-bar voice-led shapes for the current progression. One voicing
   *  style is chosen for the whole progression so the loop and the slot buttons match. */
  /** Rebuild the per-bar shapes only when the progression / voicing / tuning changed,
   *  so the loop and slot buttons keep sounding the identical (cached) voicings. */
  private ensureProgShapes() {
    const t = this.deps.tuningProvider();
    const sig = this.progResolved.map((r) => r.symbol).join(",") +
      "|" + (this.earMixAll ? "mix" : this.earShellVoicing ? "shell" : "std") +
      "|" + t.openStrings.map((n) => n.midi).join(",");
    if (sig !== this.progShapesSig) { this.buildProgShapes(); this.progShapesSig = sig; }
  }

  private buildProgShapes() {
    this.progShapes = this.voiceLeadLoop(this.progResolved.map((rc) => rc.symbol));
  }

  /** Voice-led ear-training shapes for a WHOLE looped progression, chosen together
   *  (bestPath, Viterbi, wrap-around charged) instead of greedily bar by bar: the first
   *  voiceable bar takes the E-shape grip (or the first candidate), a chord that comes
   *  back keeps its grip. null = unparsable / no voicing. Mirrors Kotlin voiceLeadLoop. */
  private voiceLeadLoop(symbols: ReadonlyArray<string>): (ChordShape | null)[] {
    const style = this.earStyle();
    const tuning = this.deps.tuningProvider();
    const cands: ChordShape[][] = symbols.map((sym) => {
      const parsed = parseChord(sym);
      if (!parsed) return [];
      return this.earShapes(this.gen(style).shapesFor(parsed[0], parsed[1], tuning, DISPLAY_FRETS));
    });
    const first = cands.find((c) => c.length > 0);
    const e = first ? first.findIndex((sh) => sh.cagedShape === CagedShape.E) : -1;
    const pick = bestPath(cands, true, e >= 0 ? e : 0, symbols);
    return cands.map((c, i) => { const k = pick[i]; return k === null ? null : c[k]; });
  }

  /** Sound bar [idx] using its precomputed voice-led shape (block-tone fallback). Shared
   *  by the loop and every slot/chord button so they always sound the same voicing. */
  private soundBar(idx: number, sustainMs: number) {
    if (!this.progResolved[idx]) return;
    this.showBarShape(idx);
    this.playBarAt(idx, sustainMs);
  }

  /** UI half of soundBar: the fretboard follows bar idx's shape. */
  private showBarShape(idx: number) {
    const shape = this.progShapes[idx] ?? null;
    this.currentPlayingShape = shape;
    if (shape) this.lastShownShape = shape;
  }

  /** Audio half of soundBar: sound bar idx at `when` (AudioContext s; undefined = now). */
  private playBarAt(idx: number, sustainMs: number, when?: number) {
    const rc = this.progResolved[idx];
    if (!rc) return;
    const parsed = parseChord(rc.symbol);
    const root = parsed ? parsed[0] : 0;
    const shape = this.progShapes[idx] ?? null;
    if (shape) {
      this.playEarChord(this.earMidis(shape), root, sustainMs, when);
    } else if (parsed) {
      const rootMidi = 52 + root;
      this.playEarChord(parsed[1].intervals.map((iv) => rootMidi + iv), root, sustainMs, when);
    }
  }

  /** Loop bars on the shared StepSequencer (review C5): every bar on the audio clock at an
   *  exact fractional-frame onset (no `60000 / bpm` truncation, no accumulated timer
   *  overshoot). Bar length read from progBpm as each bar is queued. `sound` plays bar i at
   *  its time; `onBar` runs when bar i starts sounding. Mirrors Kotlin launchBarLoop. */
  private runBarLoop(
    barCount: () => number,
    playing: () => boolean,
    sound: (i: number, sustain: number, when: number) => void,
    onBar: (i: number) => void,
  ): void {
    const audio = this.deps.audio;
    const sr = audio.sampleRate;
    const source = new ScriptSource<SeqAction, number>(null, (index) => {
      const n = barCount();
      if (n <= 0) return null;
      const i = index % n;
      const len = ChordTiming.barFrames(Math.max(this.progBpm, 10), sr);
      const sustain = ChordTiming.sustainMillis(len, sr);
      const step: ScriptStep<SeqAction, number> = {
        lengthFrames: len,
        events: [(when: number) => { if (playing()) { audio.cutReverb(when); sound(i, sustain, when); } }],
        cue: i,
      };
      return step;
    });
    runActionSequencer(audio, source, { playing, onCue: (i) => { if (playing()) onBar(i); } });
  }

  playBarOnce(idx: number) {
    this.ensureProgShapes();
    this.currentBar = idx;
    this.soundBar(idx, this.deps.sustainProvider());
    this.notify();
  }

  // Plain digits so the reference button doesn't reveal major vs minor (the point
  // of the challenge is to hear which it is).
  progCadenceLabel(): string { return "1–5–1"; }

  playProgKeyCadence() {
    this.cadenceToken++;
    const token = this.cadenceToken;
    const map = EarTrainingDegrees(this.progMode);
    void (async () => {
      for (const deg of [1, 5, 1]) {
        if (token !== this.cadenceToken) return;
        const root = degreeRoot(this.progKey, deg, this.progMode);
        this.playSymbolOnce(spellPc(root) + (map.get(deg)?.triadQuality ?? ""), 600);
        await sleep(650);
      }
    })();
  }

  toggleBarReveal(idx: number) {
    if (this.progBarRevealed.has(idx)) this.progBarRevealed.delete(idx);
    else this.progBarRevealed.add(idx);
    this.notify();
  }
  toggleKeyModeReveal() { const v = !this.keyRevealed; this.keyRevealed = v; this.modeRevealed = v; this.notify(); }

  startLoop() {
    if (this.isLooping) return;
    if (this.progResolved.length === 0) this.nextProgression();
    this.ensureProgShapes();
    this.isLooping = true;
    this.loopToken++;
    const token = this.loopToken;
    this.notify();
    // One chord per 4-beat bar on the audio clock (C5); cutReverb(when) keeps the previous
    // chord's reverb from ringing over this one.
    this.runBarLoop(
      () => this.progResolved.length,
      () => this.isLooping && token === this.loopToken,
      (i, sustain, when) => this.playBarAt(i, sustain, when),
      (i) => { this.currentBar = i; this.showBarShape(i); this.notify(); },
    );
  }

  /** The SINGLE cancellation point for both the practice looper and the Car-mode
   *  driver. Everything that already calls this — switchTab, release, the transport
   *  dock's Stop, applyChallengeQuestion, the generator setters — therefore cancels a
   *  running car exercise for free, with no new call sites to remember. */
  stopLoop() {
    this.isLooping = false;
    this.loopToken++;
    this.carToken++;
    // A cancelled exercise FREEZES its reveals (carRound is kept) rather than
    // spoiling the rest — nothing is graded, so there is nothing to lose.
    if (this.carPhase === CarPhase.Beeps || this.carPhase === CarPhase.Playing) this.carPhase = CarPhase.Idle;
    this.currentPlayingShape = null;
    this.deps.audio.stop();
    this.notify();
  }

  /** Ear-training voicing candidates: the full CAGED grips, as a guitarist plays them
   *  (dropping the 6-string ones threw away every E- and G-shape), preferring those whose
   *  bass sits at/above ~A2 (MIDI 45); falls back rather than emptying. (Mirrors Android.) */
  private earShapes(shapes: ChordShape[]): ChordShape[] {
    const high = shapes.filter((sh) => Math.min(...sh.midis) >= 45);
    return high.length > 0 ? high : shapes;
  }

  /** The pitches of an ear-training voicing: the CAGED grip exactly as a guitarist strums
   *  it (octave doublings kept), only exact unisons removed. (Mirrors EarTrainingState.earMidis on Android.) */
  private earMidis(shape: ChordShape): number[] {
    const midis = shape.midis;
    return [...new Set(midis)].sort((a, b) => a - b);
  }

  /** Sound midis as an ear-training chord at `when` (AudioContext s; undefined = now —
   *  the loops pass their exact bar onset, C5). When earBoostTonic is on, the lowest note
   *  matching rootPc is lifted to a lone note's level INSIDE the one strummed chord (D5:
   *  it used to be a separate playNote, sounding together with the next string). */
  private playEarChord(midis: ReadonlyArray<number>, rootPc: number, sustainMs: number, when?: number) {
    if (midis.length === 0) return;
    // Damp the previous chord first. `sustainMs` is honoured only by the synthesized
    // voices — a sampled instrument rings its whole buffer out — so without this the
    // last chord of a progression bleeds into the next one and smears the very harmony
    // the drill asks you to name.
    this.deps.audio.chokeChords(when);
    this.deps.audio.playChord(midis, this.deps.strumProvider(), sustainMs, Timbres.Clarity, EAR_BASS_BOOST,
      when, this.earChordGains(midis, rootPc));
  }

  /** Per-note gains for the tonic boost (undefined = off, or no note of rootPc). */
  private earChordGains(midis: ReadonlyArray<number>, rootPc: number): number[] | undefined {
    if (!this.earBoostTonic) return undefined;
    let idx = -1;
    midis.forEach((m, i) => { if (((m % 12) + 12) % 12 === rootPc && (idx < 0 || m < midis[idx])) idx = i; });
    if (idx < 0) return undefined;
    return ChordGains.tonicEmphasis(midis, idx, EAR_BASS_BOOST, EAR_TONIC_AMP, Timbres.Clarity.amplitude);
  }

  /** Play bar [idx] as a one-shot — same voice-led shape the loop uses for that bar. */
  playProgChordDirect(idx: number) {
    this.playBarOnce(idx);
  }

  // ---------- Library preview player ----------
  // A SEPARATE, self-contained looper for the progression-library overlay. It never
  // touches the quiz looper's state, so previewing a library row can't corrupt a quiz.

  /** Which library row is currently previewing (its key), or null. */
  libPlayingId: string | null = null;
  /** Bar index the library preview is currently sounding. */
  libBar = 0;
  /** Shape the library preview is currently sounding — drives the follow-along fretboard. */
  libShape: ChordShape | null = null;
  /** Lightweight per-bar hook: the UI updates ONLY the fretboard canvas here, avoiding a
   *  full-screen rerender (which would flash the whole overlay on every chord change). */
  libOnBar: (() => void) | null = null;
  private libToken = 0;

  /** Loop `chords` as a library preview tagged `id` (fixed key baked into the chords).
   *  Voice-leads like the quiz looper with a block-tone fallback, on its own state.
   *  Loops until libraryStop(). Calling it while another row plays switches cleanly. */
  libraryPlay(id: string, chords: ResolvedChord[]) {
    this.libraryStop();
    if (chords.length === 0) return;
    this.libPlayingId = id;
    this.libBar = 0;
    this.libToken++;
    const token = this.libToken;
    // The whole preview is known up front: voice-lead it as one loop (Viterbi).
    const shapes = this.voiceLeadLoop(chords.map((c) => c.symbol));
    this.notify();
    this.runBarLoop(
      () => chords.length,
      () => this.libPlayingId === id && token === this.libToken,
      (i, sustain, when) => this.libPlayChordAt(chords[i].symbol, shapes[i], sustain, when),
      // Per-bar: nudge ONLY the fretboard canvas (no full rerender → no flash).
      (i) => { this.libBar = i; this.libShape = shapes[i]; this.libOnBar?.(); },
    );
  }

  /** Stop the library preview loop and silence its notes. */
  libraryStop() {
    if (this.libPlayingId === null && this.libShape === null) { return; }
    this.libPlayingId = null;
    this.libToken++;
    this.libShape = null;
    this.deps.audio.stop();
    this.notify();
  }

  /** Sound one library chord at `when`: its voice-led shape, or — an exotic chord with no
   *  playable guitar voicing — the chord tones as a block. */
  private libPlayChordAt(symbol: string, shape: ChordShape | null, sustain: number, when: number) {
    const parsed = parseChord(symbol);
    if (!parsed) return;
    const [root, q] = parsed;
    if (shape === null) {
      const rootMidi = 52 + root;
      this.playEarChord(q.intervals.map((iv) => rootMidi + iv), root, sustain, when);
      return;
    }
    // Deduped voicing (never a full barre) + optional root boost.
    this.playEarChord(this.earMidis(shape), root, sustain, when);
  }

  // ---------- Mistake Drill ----------
  // A self-contained looper (never touches the quiz looper) that repeats ONE
  // missed progression with per-bar voicing control. Default per bar is the
  // voice-led SHELL shape (identical to the quiz loop); an override forces a
  // close-voiced inversion so the 5th's position (above/below the root) can be
  // controlled — shell drops the 5th, so the override switches to a fuller voicing.

  /** progressionKey of the progression currently drilling, or null. */
  drillKey: string | null = null;
  drillProg: Progression | null = null;
  private drillResolved: ResolvedChord[] = [];
  /** Per-bar inversion override: null = auto (voice-led shell), 0..n-1 = forced. */
  drillInversions: (number | null)[] = [];
  /** Precomputed per-bar MIDI voicings, rebuilt on any voicing change. */
  private drillMidis: number[][] = [];
  /** The voice-led grip of each drill bar (what the fretboard shows). */
  private drillShapes: (ChordShape | null)[] = [];
  /** The grip of the drill bar playing (bar 1 before the loop starts). */
  get drillBarShape(): ChordShape | null { return this.drillShapes[Math.max(this.drillBar, 0)] ?? null; }
  /** The rendition being replayed (null = none recorded, so the drill regenerates). */
  drillTake: MissedTake | null = null;
  drillBar = -1;
  private drillToken = 0;

  get isDrilling(): boolean { return this.drillKey !== null; }

  /** Question indices already counted as a mistake this challenge (dedupe so
   *  stepping back/forward can't re-count the same progression). */
  private challengeMistakesRecorded = new Set<number>();

  /** Count the CURRENT question as a miss the moment the user advances past it
   *  (press Next), if any bar was wrong — once per question. Fires incrementally
   *  through the challenge instead of all-at-the-end, so the drill list accumulates
   *  correctly (and early exits still count what was answered). */
  private recordCurrentMistakeIfWrong() {
    if (quizShouldRecordMiss(this.specialProgMode, this.challengeIndex, this.challengeTotal,
      this.challengeMistakesRecorded, this.challengeAnswers)) this.recordCurrentMistake();
  }

  /** The current question is already on the Drill list from this round. */
  get challengeCurrentMarked(): boolean { return this.challengeMistakesRecorded.has(this.challengeIndex); }

  /** "Mark wrong": put the current progression on the Drill list even though every box
   *  ends up correct — for when it took several tries to get there. It also costs the
   *  question its point in challengeScore(). Diatonic only, like misses. */
  markCurrentChallengeWrong() {
    if (!quizCanMarkWrong(this.specialProgMode, this.challengeActive, this.challengeIndex, this.challengeTotal,
      this.challengeMistakesRecorded)) return;
    this.recordCurrentMistake();
    this.notify();
  }

  private recordCurrentMistake() {
    const i = this.challengeIndex;
    this.challengeMistakesRecorded.add(i);
    const q = this.challengeLog[i];
    if (q) {
      const key = progressionKey(q.prog);
      this.deps.onProgressionMistake?.(key);
      // Which moves fooled you: the wrong bars, with the chord move into each.
      const guesses = i === this.challengeIndex ? this.challengeGuessDegree : q.guessDeg;
      const conf = barConfusionsOf(q.prog, guesses, Date.now());
      if (conf.length) this.deps.onBarConfusions?.(conf);
      // Save the rendition too: the octaves are often the whole difficulty, and they are
      // what a regenerated drill voicing throws away. This runs on Next, while the
      // current progression state IS still this question's.
      const take = this.currentTake(q);
      const enc = take ? encodeMissedTake(take) : null;
      if (enc) this.deps.onProgressionMistakeTake?.(key, enc);
    }
  }

  /** The take for question `q` as it is sounding right now: its key, and per bar the
   *  resolved symbol + the exact pitches the loop plays (earMidis of the voice-led shape,
   *  or the block-tone fallback). Null when the bars can't be voiced at all. */
  private currentTake(q: QState): MissedTake | null {
    if (this.progResolved.length !== q.resolved.length) return null;
    this.ensureProgShapes();
    return quizMissedTake(q.key, this.progResolved.map((rc) => rc.symbol),
      this.progResolved.map((_, i) => { const shape = this.progShapes[i] ?? null; return shape ? this.earMidis(shape) : null; }));
  }

  /** Start (or restart) looping the missed progression identified by [progKey].
   *
   *  When a take was recorded for it (see onProgressionMistakeTake) the loop replays THAT
   *  rendition: its key, its chord symbols and its exact pitches — the octave placement is
   *  usually why the progression fooled the ear, so regenerating a voicing here would drill
   *  a different puzzle. With no take (older misses) it falls back to the canonical key + a
   *  freshly voice-led shell, as it always did. */
  startDrill(progKey: string) {
    const prog = progressionFromKey(progKey);
    if (!prog) return;
    this.stopLoop();
    this.stopDrill();
    const take = quizDrillTake(this.deps.progressionMistakeTakeProvider?.(progKey) ?? null, prog);
    const tonic = quizDrillTonic(prog, take);
    this.drillKey = progKey;
    this.drillProg = prog;
    this.drillTake = take;
    // The SYMBOLS come from the take, so an extension the quiz rolled (Imaj7 vs I) is
    // drilled as heard — and the Roman labels are derived from those symbols, not from
    // today's chord-type level.
    this.drillResolved = quizDrillResolve(resolveProgression(prog, tonic, this.chordTypeLevel, this.rng), prog, take);
    this.drillInversions = this.drillResolved.map(() => null);
    this.rebuildDrillVoicing();
    this.drillBar = 0;
    this.drillToken++;
    const token = this.drillToken;
    this.notify();
    // BPM and drillMidis are read per bar: a tempo edit or an inversion override applies
    // from the next bar.
    this.runBarLoop(
      () => this.drillResolved.length,
      () => this.drillKey === progKey && token === this.drillToken,
      (i, sustain, when) => {
        const rc = this.drillResolved[i];
        const parsed = rc ? parseChord(rc.symbol) : null;
        const midis = this.drillMidis[i] ?? [];
        if (midis.length) this.playEarChord(midis, parsed ? parsed[0] : 0, sustain, when);
      },
      (i) => { this.drillBar = i; this.notify(); },
    );
  }

  stopDrill() {
    if (this.drillKey === null) return;
    this.drillKey = null;
    this.drillTake = null;
    this.drillBar = -1;
    this.drillToken++;
    this.deps.audio.stop();
    this.notify();
  }

  /** Number of inversions of bar [i]'s chord (root..n-1); 0 if unresolvable. */
  drillInversionCount(i: number): number {
    const rc = this.drillResolved[i];
    return rc ? quizInversionCountOf(rc.symbol) : 0;
  }

  /** Cycle bar [i]'s override: auto → root → 1st → … → last → auto. */
  cycleDrillInversion(i: number) {
    if (i < 0 || i >= this.drillInversions.length) return;
    this.drillInversions[i] = quizNextDrillInversion(this.drillInversions[i], this.drillInversionCount(i));
    this.rebuildDrillVoicing();
    this.notify();
  }

  /** Force every bar to the same inversion (2 = 5th in bass), or null = auto. */
  setAllDrillInversions(inv: number | null) {
    this.drillInversions = this.drillInversions.map((_, i) => quizClampDrillInversion(inv, this.drillInversionCount(i)));
    this.rebuildDrillVoicing();
    this.notify();
  }

  private rebuildDrillVoicing() {
    // The auto shapes are voice-led over the whole loop at once (Viterbi), regardless of
    // the overrides, so a bar the user forces back to auto still flows from its neighbours.
    // "auto" means AS HEARD when a take exists (quizDrillBarMidis).
    const shapes = this.voiceLeadLoop(this.drillResolved.map((rc) => rc.symbol));
    this.drillShapes = shapes;
    this.drillMidis = quizDrillBarMidis(this.drillResolved, this.drillInversions, shapes, this.drillTake, (s) => this.earMidis(s));
  }

  // ---------- Note2Chord ----------

  n2cChallenge: N2cChallenge | null = null;
  n2cRevealed = false;
  n2cPlaying = false;
  n2cShowFretboard = false;
  private n2cToken = 0;
  private n2cHistory: N2cChallenge[] = [];
  private n2cHistIndex = -1;
  get n2cHasPrev(): boolean { return this.n2cHistIndex > 0; }
  get n2cHasNext(): boolean { return this.n2cHistIndex >= 0 && this.n2cHistIndex < this.n2cHistory.length - 1; }

  nextN2cChallenge() {
    const c = randomN2c(this.rng);
    this.n2cChallenge = c; this.n2cRevealed = false;
    this.n2cHistIndex = quizPushHistory(this.n2cHistory, this.n2cHistIndex, c);
    this.notify();
  }
  n2cPrev() {
    if (!this.n2cHasPrev) return;
    this.n2cHistIndex--; this.n2cChallenge = this.n2cHistory[this.n2cHistIndex]; this.n2cRevealed = false; this.notify();
  }
  n2cNext() {
    if (!this.n2cHasNext) return;
    this.n2cHistIndex++; this.n2cChallenge = this.n2cHistory[this.n2cHistIndex]; this.n2cRevealed = false; this.notify();
  }
  setN2cShowFretboard(v: boolean) { this.n2cShowFretboard = v; this.notify(); }
  toggleN2cReveal() { this.n2cRevealed = !this.n2cRevealed; this.notify(); }

  /** Plays the triad, waits, then the test note on top. A plain replay is ignored while
   *  one is sounding; `restart` (a NEW question) cuts it off instead — otherwise the new
   *  question would stay silent. */
  playN2c(restart = false) {
    if (!this.n2cChallenge) this.nextN2cChallenge();
    const c = this.n2cChallenge!;
    if (this.n2cPlaying && !restart) return;
    this.n2cToken++;
    const token = this.n2cToken;
    this.n2cPlaying = true;
    this.notify();
    void (async () => {
      try {
        const midis = this.n2cShapeMidis();
        const sustain = this.deps.sustainProvider();
        // Only here: the test note below is MEANT to ring over the triad.
        this.deps.audio.chokeChords();
        if (midis.length) this.deps.audio.playChord(midis, 0, sustain, Timbres.Clarity);
        await sleep(800);
        if (token !== this.n2cToken) return;
        const testMidi = this.nearestMidiAboveChord(n2cTestNote(c), midis.length ? midis : [60]);
        this.deps.audio.playNote(testMidi, sustain);
      } finally {
        // A superseded run must not clear the newer run's flag.
        if (token === this.n2cToken) { this.n2cPlaying = false; this.notify(); }
      }
    })();
  }

  private n2cShapeMidis(): number[] {
    const c = this.n2cChallenge;
    if (!c) return [];
    const parsed = parseChord(n2cChordSymbol(c));
    if (!parsed) return [];
    const [root, q] = parsed;
    const shapes = this.gen(VoicingStyle.Standard).shapesFor(root, q, this.deps.tuningProvider(), DISPLAY_FRETS);
    const shape = eShapeOrFirst(shapes);
    if (!shape) return [];
    return shape.midis;
  }

  playN2cChord() {
    const midis = this.n2cShapeMidis();
    if (midis.length === 0) return;
    this.deps.audio.chokeChords();
    this.deps.audio.playChord(midis, 0, this.deps.sustainProvider(), Timbres.Clarity);
  }
  playN2cNote() {
    const c = this.n2cChallenge;
    if (!c) return;
    const midis = this.n2cShapeMidis();
    this.deps.audio.playNote(this.nearestMidiAboveChord(n2cTestNote(c), midis.length ? midis : [60]), this.deps.sustainProvider());
  }

  private nearestMidiAboveChord(testPc: PitchClass, chordMidis: number[]): number {
    return quizNearestMidiAboveChord(testPc, chordMidis);
  }

  // ---------- Note2Chord Challenge ----------

  n2cChallengeTotal = 10;
  n2cChActive = false;
  n2cChIndex = 0;
  n2cChScore = 0;
  n2cChGuess: string | null = null;

  n2cAnswerOptions(): string[] { return quizN2cAnswerOptions(); }
  startN2cChallenge() { this.n2cChActive = true; this.n2cChIndex = 0; this.n2cChScore = 0; this.n2cChGuess = null; this.markChallengeStart("note2chord"); this.nextN2cChallenge(); this.playN2c(true); }
  guessN2c(label: string) {
    if (!this.n2cChActive || this.n2cChGuess !== null) return;
    this.n2cChGuess = label;
    if (this.n2cChallenge && label === n2cAnswerLabel(this.n2cChallenge)) this.n2cChScore++;
    this.notify();
  }
  advanceN2cChallenge() {
    if (!this.n2cChActive) return;
    if (this.n2cChIndex >= this.n2cChallengeTotal - 1) { this.n2cChIndex = this.n2cChallengeTotal; this.reportChallengeDone("note2chord", this.n2cChScore, this.n2cChallengeTotal); this.notify(); return; }
    this.markElapsed("note2chord");
    this.n2cChIndex++; this.n2cChGuess = null; this.nextN2cChallenge(); this.playN2c(true);
  }
  exitN2cChallenge() { this.n2cChActive = false; this.n2cChIndex = 0; this.n2cChGuess = null; this.notify(); }

  // ---------- Progression Challenge ----------

  challengeTotal = 10;
  /** Question source. "drill" draws strictly from the tracked Drill list (weighted by miss
   *  count, no auto-retire — the list only changes via normal miss tracking and ✕); it
   *  falls back to the generator whenever the list is empty. Switchable mid-challenge;
   *  applies from the next question on. */
  challengeSource: ChallengeSource = "generator";
  challengeAnswers: (boolean | null)[] = [];
  challengeBarsCorrect: number[] = [];
  challengeIndex = 0;
  challengeActive = false;
  challengeRevealed = false;
  private challengeStartMs = 0;
  /** Time spent up to the last Next (see kindElapsed). */
  private challengeElapsedMs = 0;
  challengeDurationMs = 0;

  challengeGuessDegree: (number | null)[] = [null, null, null, null];
  challengeGuessExt: (string | null)[] = [null, null, null, null];
  /** Per-bar display label of the user's keyboard answer (e.g. "V7", "iv");
   *  null = the bar's square is empty. */
  challengeGuessLabel: (string | null)[] = [null, null, null, null];
  /** Per-bar flag: user answered the harmonic-minor dominant (major V/V7), not the
   *  natural `v`. Set only by the minor keyboard's "V7" key (harmonic toggle on);
   *  scoring requires it to match whether the bar is a dominantBars bar. */
  challengeGuessDominant: boolean[] = [false, false, false, false];

  /**
   * The answer pad follows the PLAYHEAD, so a hand on the keyboard can answer each bar
   * as it sounds instead of tapping the square first.
   *
   * Armed per question and disarmed by the first manual square tap: choosing a slot by
   * hand says "I want to work this bar", and having the pad walk away mid-answer on the
   * next bar boundary is exactly the frustration this must not cause. The next question
   * re-arms it (see `applyChallengeQuestion`), so the disarm never outlives the
   * progression that caused it.
   */
  challengeFollowPlayhead = true;

  /** False once the user has hand-picked a bar in the CURRENT question. */
  challengeFollowArmed = true;

  /** True when the answer pad should currently track `currentBar`. */
  get challengeFollowingPlayhead(): boolean {
    return this.challengeFollowPlayhead && this.challengeFollowArmed && this.isLooping;
  }

  /** A manual bar pick — stops the pad following for the rest of this question. */
  disarmChallengeFollow(): void { this.challengeFollowArmed = false; }

  /** Undo `disarmChallengeFollow`: hand the answer pad back to the playhead. */
  rearmChallengeFollow(): void { this.challengeFollowArmed = true; this.notify(); }

  /** Whether a wrong bar also prints the correct chord under its ✘. Off by default —
   *  a miss should send you back to listening, not hand you the answer. */
  challengeShowAnswerOnMiss = false;
  toggleChallengeShowAnswerOnMiss(): void { this.challengeShowAnswerOnMiss = !this.challengeShowAnswerOnMiss; this.notify(); }

  /** True once EVERY bar of the current question carries a verdict — i.e. the user has
   *  committed an answer everywhere, so naming the progression outright can no longer
   *  spoil it. Gates the relative-minor reading in the tonic banner. */
  get challengeAllBarsAnswered(): boolean { return this.challengeGrader().allAnswered(); }

  /** Answer-keyboard "shift": false shows the MAJOR Roman row, true the MINOR row.
   *  Both label the same seven shared diatonic chords. */
  keyboardMinor = false;

  startChallenge() {
    this.challengeAnswers = Array(this.challengeTotal).fill(null);
    this.challengeBarsCorrect = Array(this.challengeTotal).fill(0);
    this.challengeIndex = 0;
    this.challengeRevealed = false;
    this.challengeActive = true;
    this.challengeStartMs = Date.now();
    this.challengeElapsedMs = 0;
    this.challengeDurationMs = 0;
    this.challengeMistakesRecorded.clear();
    // Fresh question history; generate the first question honoring current settings.
    this.challengeLog = [];
    const q = this.freshChallengeQuestion();
    this.challengeLog.push(q);
    this.applyChallengeQuestion(q);
  }

  private finalizeCurrentQuestion() {
    if (!this.challengeActive || this.challengeIndex >= this.challengeTotal) return;
    const degrees = this.progProgression?.degrees;
    if (!degrees) return;
    const correctCount = this.challengeGrader().skipCreditCount();
    if (correctCount === null) return;
    if (this.challengeIndex < this.challengeBarsCorrect.length) this.challengeBarsCorrect[this.challengeIndex] = correctCount;
    this.challengeAnswers[this.challengeIndex] = correctCount === degrees.length;
  }

  advanceChallenge() {
    if (!this.challengeActive) return;
    this.saveChallengeGuesses();
    this.finalizeCurrentQuestion();
    this.recordCurrentMistakeIfWrong();   // count THIS progression now (on Next)
    if (this.challengeIndex >= this.challengeTotal - 1) {
      this.challengeIndex = this.challengeTotal;
      this.challengeDurationMs = Date.now() - this.challengeStartMs;
      this.stopLoop();
      this.deps.onProgressionChallengeComplete(this.challengeScore(), this.challengeTotal, this.challengeDurationMs);
      this.notify();
      return;
    }
    this.challengeElapsedMs = Date.now() - this.challengeStartMs;
    const next = this.challengeIndex + 1;
    if (next < this.challengeLog.length) {
      // Revisiting a question we've already seen — restore it (and its answers).
      this.challengeIndex = next;
      this.applyChallengeQuestion(this.challengeLog[next]);
    } else {
      const q = this.freshChallengeQuestion();
      this.challengeLog.push(q);
      this.challengeIndex = next;
      this.applyChallengeQuestion(q);
    }
  }

  exitChallenge() { this.challengeActive = false; this.challengeRevealed = false; this.challengeIndex = 0; this.stopLoop(); this.notify(); }

  /** Score = progressions right out of challengeTotal. A progression scores only when every
   *  bar is right AND it was not sent to the Drill list ("Mark wrong" counts as a miss — it
   *  took several tries). Bars no longer score on their own. Mirror of Kotlin challengeScore. */
  challengeScore(): number {
    return quizScore(this.challengeAnswers, this.challengeMistakesRecorded);
  }

  private resetChallengeGuesses() {
    this.challengeGuessDegree = [null, null, null, null];
    this.challengeGuessExt = [null, null, null, null];
    this.challengeGuessLabel = [null, null, null, null];
    this.challengeGuessDominant = [false, false, false, false];
  }

  // ---- question history so the user can step back and forward ----

  private challengeLog: QState[] = [];

  setChallengeSource(s: ChallengeSource) { this.challengeSource = s; this.notify(); }

  /** Number of progressions currently in the Drill pool (tracked mistakes). */
  get drillPoolSize(): number {
    return Object.keys(this.deps.progressionMistakesProvider?.() ?? {}).length;
  }

  /** Weighted draw from the tracked Drill list: a progression missed 3× is three times as
   *  likely as one missed once. Avoids the same progression twice in a row when the pool
   *  allows. Returns null when nothing is tracked (caller falls back to the generator). */
  private drillSourceQuestion(): QState | null {
    const last = this.challengeLog[this.challengeLog.length - 1];
    const lastKey = last ? progressionKey(last.prog) : null;
    const picked = quizPickDrillProgression(Object.entries(this.deps.progressionMistakesProvider?.() ?? {}), lastKey, this.rng);
    if (!picked) return null;
    const prog = picked[1];
    const key = quizQuestionKey(this.fixedKey, this.rng);
    return {
      key, mode: prog.mode, prog, resolved: this.resolveCurrent(prog, key),
      guessDeg: [null, null, null, null],
      guessExt: [null, null, null, null],
      guessLabel: [null, null, null, null],
      guessDom: [false, false, false, false],
    };
  }

  /** The next challenge question: never one already asked in this challenge, and (as far
   *  as the settings allow) none of the chords of the question just heard. */
  private freshChallengeQuestion(): QState {
    const used = new Set(this.challengeLog.map((q) => progressionKey(q.prog)));
    const previous = this.challengeLog[this.challengeLog.length - 1]?.resolved ?? [];
    return quizDrawFresh(() => this.drawChallengeQuestion(), (c) => quizFreshQuestionCost(c.prog, c.resolved, used, previous));
  }

  /** The trouble list: the curated progressions that train the moves you get wrong most
   *  (wrong bars, missed progressions, interval misses), honouring Major/Minor. */
  troubleList(): TroubleItem[] {
    return buildTroubleList(
      troubleMoveWeights(this.deps.barConfusionsProvider?.() ?? [],
        Object.entries(this.deps.progressionMistakesProvider?.() ?? {}), this.deps.intervalMissesProvider?.() ?? []),
      troubleCandidates(this.includeMajor, this.includeMinor));
  }

  /** A weighted draw from troubleList() in a fresh key; null when nothing is known yet. */
  private troubleSourceQuestion(): QState | null {
    const last = this.challengeLog[this.challengeLog.length - 1];
    const prog = pickTroubleItem(this.troubleList(), last ? progressionKey(last.prog) : null, this.rng)?.prog;
    if (!prog) return null;
    const key = quizQuestionKey(this.fixedKey, this.rng);
    return {
      key, mode: prog.mode, prog, resolved: this.resolveCurrent(prog, key),
      guessDeg: [null, null, null, null],
      guessExt: [null, null, null, null],
      guessLabel: [null, null, null, null],
      guessDom: [false, false, false, false],
    };
  }

  private drawChallengeQuestion(): QState {
    if (this.challengeSource === "drill") {
      const q = this.drillSourceQuestion();
      if (q) return q;
    }
    if (this.challengeSource === "trouble") {
      const q = this.troubleSourceQuestion();
      if (q) return q;
    }
    return this.generatedQuestion();
  }

  /** One draw from the generator, honoring the current settings. */
  private generatedQuestion(): QState {
    // The I→iii drill is major-only; otherwise honor the Major/Minor include flags.
    const mode = quizFreshQuestionMode(this.includeMajor, this.includeMinor, this.iiiFocusMode, this.rng);
    const key = quizQuestionKey(this.fixedKey, this.rng);
    const prog = randomProgression(mode, this.rng, this.progFocus, this.earHarmonicMinor);
    return {
      key, mode, prog, resolved: this.resolveCurrent(prog, key),
      guessDeg: [null, null, null, null],
      guessExt: [null, null, null, null],
      guessLabel: [null, null, null, null],
      guessDom: [false, false, false, false],
    };
  }

  /** Make [q] the live question (prog* + guesses), resetting reveals. */
  private applyChallengeQuestion(q: QState) {
    this.progTranspose = 0;
    this.progKey = q.key;
    this.progMode = q.mode;
    this.progProgression = q.prog;
    this.progResolved = q.resolved;
    this.challengeGuessDegree = q.guessDeg;
    this.challengeGuessExt = q.guessExt;
    this.challengeGuessLabel = q.guessLabel;
    this.challengeGuessDominant = q.guessDom;
    this.progBarRevealed = new Set();
    this.keyRevealed = false;
    this.modeRevealed = false;
    this.currentBar = 0;
    this.challengeRevealed = false;
    this.challengeFollowArmed = true;   // a fresh progression re-arms follow-the-playhead
    // A different progression is now loaded, so the loop always STOPS — it used to
    // carry over and start sounding the next question the instant you hit Next,
    // before you were ready to listen. Every question is played on demand.
    this.stopLoop();
    this.notify();
  }

  /** Persist the live guesses back into the log for the current index. */
  private saveChallengeGuesses() {
    const q = this.challengeLog[this.challengeIndex];
    if (!q) return;
    q.guessDeg = this.challengeGuessDegree;
    q.guessExt = this.challengeGuessExt;
    q.guessLabel = this.challengeGuessLabel;
    q.guessDom = this.challengeGuessDominant;
  }

  /** True when stepping back to an earlier question is possible. */
  get canGoPrevChallenge(): boolean {
    return this.challengeActive && this.challengeIndex >= 1 && this.challengeIndex < this.challengeTotal;
  }

  /** Step back to the previous question, restoring its saved answers. */
  previousChallengeQuestion() {
    if (!this.canGoPrevChallenge) return;
    this.saveChallengeGuesses();
    this.finalizeCurrentQuestion();
    this.challengeIndex--;
    this.applyChallengeQuestion(this.challengeLog[this.challengeIndex]);
  }

  get challengeNeedsExt(): boolean { return quizNeedsExt(this.earMixAll, this.chordTypeLevel); }

  /** The harmonic-minor dominant can be a bar: its suffixes (Extended "7b9") join the options. */
  private get dominantInPlay(): boolean {
    return quizDominantInPlay(this.progMode, this.earHarmonicMinor, this.progProgression);
  }

  /** Distinct extension-label options for the current mode + level (quizExtOptions). */
  challengeExtOptions(): string[] {
    return quizExtOptions(this.progMode, this.chordTypeLevel, this.earMixAll, this.dominantInPlay);
  }

  /** Diatonic extension suffixes to offer for a keyboard key ([majorRel]) in
   *  Extended mode, in the actual key's mode — so after picking a degree the
   *  extension row shows only what's valid on THAT chord. Mix keeps the union. */
  challengeExtOptionsForDegree(majorRel: number): string[] {
    return quizExtOptionsForDegree(majorRel, this.progMode, this.chordTypeLevel, this.earMixAll, this.dominantInPlay);
  }

  /** The pure grader of the live question and its guesses. */
  private challengeGrader(): QuizBarGrader {
    return new QuizBarGrader(this.progProgression, this.progMode, this.progResolved, this.challengeNeedsExt,
      this.challengeGuessDegree, this.challengeGuessExt, this.challengeGuessDominant);
  }

  correctExtLabel(i: number): string {
    return quizCorrectExtLabel(this.progProgression, this.progMode, this.progResolved, i);
  }

  challengeBarCorrect(i: number): boolean | null { return this.challengeGrader().barCorrect(i); }

  /** True when bar [i] of the current progression sounds the harmonic-minor dominant
   *  (a major V / V7 in a minor key) rather than a natural diatonic degree. */
  challengeBarIsDominant(i: number): boolean { return quizBarIsDominant(this.progProgression, this.progMode, i); }

  /** Bar [i]'s Roman as the ANSWER should read it: named from the relative tonic when the
   *  progression opens on it (a major vi7 opener is heard as i7, so its I chord is
   *  bIIImaj7, not Imaj7 — see [openingRelativeLabel]). */
  barRoman(i: number): string {
    const label = this.progResolved[i]?.romanLabel;
    if (label === undefined) return "";
    return this.progProgression ? openingRelativeLabel(this.progProgression, i, label) : label;
  }

  /** The longest run of 3+ chords moving round the circle of fifths in the CURRENT
   *  progression (any generator — read off the resolved roots), or null. */
  get circleRun(): CircleRun | null {
    return findCircleRun(this.progResolved.map((rc) => rc.root));
  }

  /** Show the circle-motion banner only once every slot is filled — it names bars, so
   *  before that it would be a spoiler. Practice: every bar revealed (diatonic) or the
   *  answer card open (advanced/circle). Challenge: every bar answered. */
  get circleBannerVisible(): boolean {
    if (this.circleRun === null) return false;
    if (!this.progProgression) return this.advRevealed;
    return this.earMode === EarMode.Challenge
      ? this.challengeAllBarsAnswered
      : this.progResolved.every((_, i) => this.progBarRevealed.has(i));
  }

  /**
   * The revealed correct Roman for bar [i], marked "(major)" or "(minor)" whenever the
   * numeral alone is ambiguous — a minor key's harmonic dominant prints exactly like the
   * major key's "V7", so an unmarked answer looked identical to the wrong guess beside
   * it. Unambiguous numerals (iv vs IV, iii vs bIII) are returned untouched — see
   * [romanIsModeAmbiguous].
   */
  challengeAnswerLabel(i: number): string {
    const roman = this.barRoman(i);
    return romanIsModeAmbiguous(roman)
      ? `${roman} ${romanModeTag(this.challengeBarIsDominant(i))}` : roman;
  }

  /** "(major)"/"(minor)" for bar [i]'s ANSWER — which Roman system the key you tapped
   *  belongs to; null when the label needs no disambiguating. Only the major row's
   *  degree 5 and the harmonic-dominant key can produce an ambiguous label. */
  challengeGuessTag(i: number): string | null {
    const label = this.challengeGuessLabel[i];
    if (label == null || !romanIsModeAmbiguous(label)) return null;
    return romanModeTag(this.challengeGuessDominant[i]);
  }

  get challengeCombinedMode(): boolean { return quizCombinedMode(this.earMixAll, this.chordTypeLevel); }

  /** Labels for the "hear the degrees" reference palette — PLAIN Arabic numbers
   *  1..7, never Roman numerals / qualities, so hearing a degree doesn't give away
   *  whether the key is major or minor. */
  challengeReferenceLabels(): [number, string][] {
    return [...EarTrainingDegrees(this.progMode).keys()].sort((a, b) => a - b).map((deg) => [deg, String(deg)]);
  }

  /** Header ↻: start the CURRENT question over — same progression, its answers
   *  cleared, playhead back to bar 1. Restarting all `challengeTotal` questions lives
   *  in the "More tools" fold. */
  restartChallengeQuestion() {
    if (!this.challengeActive || this.challengeIndex >= this.challengeTotal) return;
    const q = this.challengeLog[this.challengeIndex];
    if (!q) return;
    q.guessDeg = [null, null, null, null];
    q.guessExt = [null, null, null, null];
    q.guessLabel = [null, null, null, null];
    q.guessDom = [false, false, false, false];
    this.applyChallengeQuestion(q);
  }

  rerollChallengeQuestion() {
    if (!this.challengeActive) { this.resetChallengeGuesses(); this.nextProgression(); return; }
    const q = this.freshChallengeQuestion();
    if (this.challengeIndex >= 0 && this.challengeIndex < this.challengeLog.length) this.challengeLog[this.challengeIndex] = q;
    else this.challengeLog.push(q);
    this.applyChallengeQuestion(q);
  }

  // ---- degree-keyboard answering ----

  /** Roman labels for the 7 keyboard keys in the currently-shown system, paired
   *  with the relative-major degree (1..7) each key represents. */
  keyboardKeys(): [number, string][] { return quizKeyboardKeys(this.keyboardMinor, this.challengeCombinedMode); }

  toggleKeyboardShift() { this.keyboardMinor = !this.keyboardMinor; this.notify(); }

  /** Show the dedicated harmonic-minor dominant ("V7") answer key: minor keyboard row +
   *  harmonic-minor option on. Lets the user mark a major V distinctly from natural `v`. */
  get harmonicDominantVisible(): boolean { return this.keyboardMinor && this.earHarmonicMinor; }
  /** The relative-major degree the harmonic-dominant key answers as (minor degree 5). */
  get harmonicDominantMajDeg(): number { return majorRelativeDegree(5, TrainingMode.Minor); }
  /** Label for the harmonic-dominant answer key ("V7" in fixed-7ths mode, else "V"). */
  harmonicDominantLabel(): string { return this.challengeCombinedMode ? "V7" : "V"; }

  /**
   * Commit a keyboard answer for [bar]. [majorRel] is the relative-major degree the
   * tapped key stands for (so a major-row and the equivalent minor-row key produce
   * the same answer); it is converted into the actual key's mode for scoring. [roman]
   * is the tapped key's label; [ext] is the chosen extension suffix when the level
   * needs one (ignored for triads; forced to the diatonic 7th in fixed-7ths mode).
   */
  guessChallengeKeyboard(bar: number, majorRel: number, roman: string, ext: string | null, dominant = false) {
    if (!this.challengeActive || bar < 0 || bar > 3) return;
    // The harmonic dominant answers with MINOR_DOMINANT (major V) rather than natural `v`;
    // the label is what shows in the square (quizKeyboardAnswer).
    const a = quizKeyboardAnswer(majorRel, roman, ext, dominant, this.progMode, this.challengeCombinedMode, this.challengeNeedsExt);
    this.challengeGuessDegree[bar] = a.degree;
    this.challengeGuessDominant[bar] = dominant;
    if (a.ext !== null) this.challengeGuessExt[bar] = a.ext;
    this.challengeGuessLabel[bar] = a.label;
    this.maybeAutoMark();
    this.notify();
  }

  /** Clear bar [bar]'s keyboard answer (empties its square). */
  clearChallengeBar(bar: number) {
    if (bar < 0 || bar > 3) return;
    this.challengeGuessDegree[bar] = null;
    this.challengeGuessExt[bar] = null;
    this.challengeGuessLabel[bar] = null;
    this.challengeGuessDominant[bar] = false;
    this.notify();
  }

  private maybeAutoMark() {
    if (!this.challengeActive || this.challengeIndex >= this.challengeTotal) return;
    if (this.challengeAnswers[this.challengeIndex] != null) return;
    const degrees = this.progProgression?.degrees;
    if (!degrees) return;
    const correctCount = this.challengeGrader().autoMarkCount();
    if (correctCount === null) return;
    if (this.challengeIndex < this.challengeBarsCorrect.length) this.challengeBarsCorrect[this.challengeIndex] = correctCount;
    this.challengeAnswers[this.challengeIndex] = correctCount === degrees.length;
  }

  // ---------- Chord Flavor ----------

  flavorPalette = ["", "m", "dim", "aug", "sus2", "sus4", "6", "m6", "7", "maj7", "m7", "m7b5", "add9", "9", "m9", "maj9", "11", "13"];
  flavorAllowed = new Set<string>(["", "m", "7", "maj7", "m7"]);
  flavorIncludeMajor = true;
  flavorIncludeMinor = true;
  flavorKey: PitchClass = 0;
  flavorDegree = 1;
  flavorQuality = "";
  flavorRevealed = false;
  flavorGuessDegree: number | null = null;
  flavorGuessQuality: string | null = null;
  flavorPlaying = false;
  flavorStarted = false;
  flavorShowFretboard = false;
  flavorMode = TrainingMode.Major;
  private flavorToken = 0;
  setFlavorShowFretboard(v: boolean) { this.flavorShowFretboard = v; this.notify(); }

  /**
   * Flavors to present as guess/audition options (#4): only those diatonic in the
   * current key/mode and enabled. If a degree is being guessed, narrow to flavors
   * diatonic for THAT degree. Falls back to the full enabled set if empty.
   */
  flavorQualityOptions(forDegree: number | null = null): string[] {
    return quizFlavorQualityOptions(this.flavorPalette, this.flavorMode, this.flavorAllowed, forDegree);
  }

  toggleFlavorAllowed(sym: string) {
    if (this.flavorAllowed.has(sym)) this.flavorAllowed.delete(sym); else this.flavorAllowed.add(sym);
    this.notify();
  }
  private flavorRootPc(): PitchClass { return degreeRoot(this.flavorKey, this.flavorDegree, this.flavorMode); }
  flavorChordSymbol(): string { return spellPc(this.flavorRootPc()) + this.flavorQuality; }
  flavorDegreeRoman(): string { return EarTrainingDegrees(this.flavorMode).get(this.flavorDegree)?.roman ?? `${this.flavorDegree}`; }
  flavorCadenceLabel(): string { return this.flavorMode === TrainingMode.Major ? "I–V–I" : "i–V–i"; }

  newFlavorChallenge() {
    this.drawFlavorQuestion();
    this.soundFlavorQuestion();
  }

  private drawFlavorQuestion() {
    // Only diatonic chords the user enabled (all diatonic when the palette excludes every one).
    const draw = quizDrawFlavor(this.fixedKey, this.flavorIncludeMajor, this.flavorIncludeMinor, this.flavorAllowed, this.rng);
    this.flavorKey = draw.key;
    this.flavorMode = draw.mode;
    this.flavorDegree = draw.degree;
    this.flavorQuality = draw.quality;
    this.flavorRevealed = false;
    this.flavorGuessDegree = null;
    this.flavorGuessQuality = null;
    this.flavorStarted = true;
  }

  private soundFlavorQuestion() {
    this.flavorToken++;
    const token = this.flavorToken;
    this.flavorPlaying = true;
    this.notify();
    void (async () => {
      try {
        await this.playCadenceInline(token, this.flavorMode, this.flavorKey);
        await sleep(400);
        if (token === this.flavorToken) this.playSymbolOnce(this.flavorChordSymbol(), this.deps.sustainProvider());
      } finally {
        // A superseded run must not clear the newer question's flag (else Replay could
        // bump the token and silence the new question's chord).
        if (token === this.flavorToken) { this.flavorPlaying = false; this.notify(); }
      }
    })();
  }

  replayFlavorCadence() {
    if (this.flavorPlaying) return;
    this.flavorToken++;
    const token = this.flavorToken;
    this.flavorPlaying = true;
    this.notify();
    void (async () => {
      try { await this.playCadenceInline(token, this.flavorMode, this.flavorKey); }
      finally { if (token === this.flavorToken) { this.flavorPlaying = false; this.notify(); } }
    })();
  }

  playFlavorChord() { this.playSymbolOnce(this.flavorChordSymbol(), this.deps.sustainProvider()); }
  toggleFlavorReveal() { this.flavorRevealed = !this.flavorRevealed; this.notify(); }
  setFlavorGuessDegree(deg: number) { this.flavorGuessDegree = deg; this.auditionFlavorDegree(deg); this.notify(); }
  setFlavorGuessQuality(q: string) { this.flavorGuessQuality = q; this.auditionFlavorQuality(q); this.notify(); }

  auditionFlavorDegree(deg: number) {
    this.playSymbolOnce(spellPc(degreeRoot(this.flavorKey, deg, this.flavorMode)) + this.flavorQuality, this.deps.sustainProvider());
  }
  auditionFlavorQuality(qual: string) { this.playSymbolOnce(spellPc(this.flavorRootPc()) + qual, this.deps.sustainProvider()); }
  /** Play a diatonic-degree reference for the challenge palette. Conforms to the
   *  progression's voicings: if [deg] appears in the current progression, play that
   *  bar's EXACT cached voice-led shape; otherwise voice the degree with the SAME
   *  ear-training style (shell/standard, earShapes/earMidis + bass boost) — so a
   *  reference chord never sounds like a different voicing than the progression. */
  /** Degree reference palette plays full chords (default) or single root notes. */
  degreeRefChords = true;
  toggleDegreeRefChords() { this.degreeRefChords = !this.degreeRefChords; this.notify(); }
  /** Answer-pad gesture swap (GUI review §3.2, owner decision 2026-12-08): false
   *  (default) = tap a degree key answers, long-press plays it without answering;
   *  true = tap plays, long-press answers. Persisted. Mirrors Kotlin degreeKeyTapAuditions. */
  degreeKeyTapAuditions = false;
  setDegreeKeyTapAuditions(v: boolean): void { this.degreeKeyTapAuditions = v; this.notify(); }
  /** The one-time "Long-press a key to hear it" coach mark was dismissed (or the user
   *  already long-pressed a key). Persisted so it shows once per install. */
  auditionCoachSeen = false;
  markAuditionCoachSeen(): void { if (this.auditionCoachSeen) return; this.auditionCoachSeen = true; this.notify(); }

  auditionProgDegree(deg: number) {
    // Note mode: just the degree's root, mid guitar register — the bare scale step,
    // no quality information at all.
    if (!this.degreeRefChords) {
      const root = degreeRoot(this.progKey, deg, this.progMode);
      // Anchored to the tonic so 1 is always the lowest and 2..7 ascend above it
      // (52 + root put the octave at the mercy of the pc wrap point).
      this.playEarChord([degreeRefMidi(this.progKey, deg, this.progMode)], root, this.deps.sustainProvider());
      return;
    }
    this.ensureProgShapes();
    const progIdx = this.progProgression?.degrees.indexOf(deg) ?? -1;
    const cached = progIdx >= 0 ? this.progShapes[progIdx] : null;
    if (cached) {
      const p = parseChord(this.progResolved[progIdx].symbol);
      this.playEarChord(this.earMidis(cached), p ? p[0] : 0, this.deps.sustainProvider());
      return;
    }
    const level = this.earMixAll ? ChordTypeLevel.Sevenths : this.chordTypeLevel;
    const parsed = parseChord(resolveDegree(deg, this.progKey, this.progMode, level, this.rng).symbol);
    if (!parsed) return;
    const [root, q] = parsed;
    const shapes = this.earShapes(this.gen(this.earStyle()).shapesFor(root, q, this.deps.tuningProvider(), DISPLAY_FRETS));
    const shape = eShapeOrFirst(shapes) ?? null;
    if (shape) this.playEarChord(this.earMidis(shape), root, this.deps.sustainProvider());
    else this.playEarChord(q.intervals.map((iv) => 52 + root + iv), root, this.deps.sustainProvider());
  }

  // Flavor Challenge
  flavorChallengeTotal = 10;
  flavorChActive = false;
  flavorChIndex = 0;
  flavorChScore = 0;
  flavorChAnswered = false;

  startFlavorChallenge() { this.flavorChActive = true; this.flavorChIndex = 0; this.flavorChScore = 0; this.flavorChAnswered = false; this.markChallengeStart("flavor"); this.newFlavorChallenge(); }
  submitFlavorGuess() {
    if (!this.flavorChActive || this.flavorChAnswered) return;
    if (this.flavorGuessDegree == null || this.flavorGuessQuality == null) return;
    this.flavorChAnswered = true;
    this.flavorRevealed = true;
    if (quizFlavorGuessCorrect(this.flavorGuessDegree, this.flavorGuessQuality, this.flavorDegree, this.flavorQuality)) this.flavorChScore++;
    this.notify();
  }
  advanceFlavorChallenge() {
    if (!this.flavorChActive) return;
    if (this.flavorChIndex >= this.flavorChallengeTotal - 1) { this.flavorChIndex = this.flavorChallengeTotal; this.reportChallengeDone("flavor", this.flavorChScore, this.flavorChallengeTotal); this.notify(); return; }
    this.markElapsed("flavor");
    this.flavorChIndex++; this.flavorChAnswered = false; this.newFlavorChallenge();
  }
  exitFlavorChallenge() { this.flavorChActive = false; this.flavorChIndex = 0; this.flavorChAnswered = false; this.notify(); }

  // ---------- Advanced progressions ----------

  advancedMode = false;
  /** 4-chord circle-of-fifths windows; reuses the advanced flow, mutually exclusive. */
  circleMode = false;
  /** I→iii recognition drill — stays in the DIATONIC multiple-choice flow, just swaps
   *  the draw pool to III_FOCUS_PROGRESSIONS. NOT "special". */
  iiiFocusMode = false;
  /** 3rd-vs-6th discrimination drill — like iiiFocusMode it stays in the DIATONIC
   *  multiple-choice flow and only swaps the draw pool (thirdSixthPrimaryPool +
   *  a 30% slice of 1↔6 foils). NOT "special". */
  third6FocusMode = false;

  /** The draw pool the diatonic generator should use, from the focus-drill flags. */
  get progFocus(): ProgFocus {
    return this.iiiFocusMode ? ProgFocus.Iiii : this.third6FocusMode ? ProgFocus.ThirdVsSixth : ProgFocus.None;
  }
  advProg: NamedProgression | null = null;
  advRevealed = false;

  /** True when a "special" generator (advanced or circle) is active. The I→iii drill
   *  is NOT special — it uses the diatonic view. */
  get specialProgMode(): boolean { return this.advancedMode || this.circleMode; }

  /** Famous songs built on the CURRENT progression (library data) — for the Songs popup
   *  in Practice and Challenge. Best-effort across generators: diatonic by degrees,
   *  advanced by name, circle by matching the roman line to a window. */
  currentProgressionSongs(): SongExample[] {
    if (this.advancedMode) return this.advProg ? songsForAdvanced(this.advProg.name) : [];
    if (this.circleMode) {
      if (!this.advProg) return [];
      const line = namedRomanLine(this.advProg);
      const win = CIRCLE_WINDOWS.find((w) => w.romanLine === line);
      return win ? songsForCircleWindow(win.id) : [];
    }
    if (!this.progProgression) return [];
    return (this.progProgression.dominantBars?.length)
      ? songsForHarmonicMinor(this.progProgression)
      : songsForDiatonic(this.progProgression);
  }

  /** PDF-imported EXTRA songs for the current progression, shown behind "Show more"
   *  in the Songs popup. Diatonic only (advanced/circle have no imported extras). */
  currentProgressionImportedSongs(): SongExample[] {
    if (this.advancedMode || this.circleMode) return [];
    return this.progProgression ? importedSongsForDiatonic(this.progProgression) : [];
  }
  /** Which advanced pool advancedMode draws from: "advanced" | "sus" | "advanced2". */
  advCategory: "advanced" | "sus" | "advanced2" = "advanced";
  setAdvancedMode(v: boolean) { this.advancedMode = v; if (v) { this.advCategory = "advanced"; this.circleMode = false; this.iiiFocusMode = false; this.third6FocusMode = false; } this.stopLoop(); this.notify(); }
  /** Enter an advanced category (sets advancedMode); cat picks the draw pool. */
  setAdvancedCategory(cat: "advanced" | "sus" | "advanced2") { this.advCategory = cat; this.advancedMode = true; this.circleMode = false; this.iiiFocusMode = false; this.third6FocusMode = false; this.stopLoop(); this.notify(); }
  setCircleMode(v: boolean) { this.circleMode = v; if (v) { this.advancedMode = false; this.iiiFocusMode = false; this.third6FocusMode = false; } this.stopLoop(); this.notify(); }
  setIiiFocusMode(v: boolean) { this.iiiFocusMode = v; if (v) { this.advancedMode = false; this.circleMode = false; this.third6FocusMode = false; } this.stopLoop(); this.notify(); }
  setThird6FocusMode(v: boolean) { this.third6FocusMode = v; if (v) { this.advancedMode = false; this.circleMode = false; this.iiiFocusMode = false; } this.stopLoop(); this.notify(); }

  // ---------- Car mode (hands-free progression drill) ----------
  // One exercise: CarMode.BEEPS lead-in beeps, then the progression sounds
  // CarMode.ROUNDS times, revealing one more chord slot per round from the 2nd on.
  // NEVER graded — it touches none of the challenge scoring state, so you can leave a
  // half-finished challenge, drive, and come back to it intact.

  carPhase: CarPhase = CarPhase.Idle;
  /** 0 = not started; 1..CarMode.ROUNDS while running. */
  carRound = 0;
  /** Exercises drawn this car session (header readout only). */
  carExerciseCount = 0;
  carAutoAdvance = true;

  /** Speak each chord's function aloud as it is revealed.
   *
   *  TODO(car-voice): default to FALSE once this has been road-tested — it is on now
   *  only so the feature is exercised without having to find the switch first. */
  carSpeakChords = true;

  /** Level of the spoken label, 0..1. A slider rather than a constant: "under the music"
   *  and "audible in a moving car" are not the same level, and which one you want depends
   *  on the car. */
  // Explicitly `number`: CarMode is `as const`, so SPEECH_VOLUME's inferred type is the
  // literal 0.9 and the field would reject every other value the slider produces.
  carSpeechVolume: number = CarMode.SPEECH_VOLUME;

  /** Slots already spoken in THIS exercise, so a label is voiced once as it appears and
   *  not again on every following bar. Cleared by `beginCarExercise` along with the
   *  tapped-slot peeks. */
  private carSpokenSlots = new Set<number>();
  private carToken = 0;
  private carBeep: Float32Array | null = null;
  private carBeepRate = 0;

  /** Slots the driver peeked at by TAPPING, for this exercise only. Cleared by every
   *  `beginCarExercise` — draw, replay and the auto-advance chain all go through it —
   *  so a peek can never leak into the next progression. */
  carTappedSlots = new Set<number>();

  /** Slots the SCHEDULE has revealed right now — DERIVED, never stored, so it cannot go
   *  stale. Gated on the playhead: a round's new slot lights up when the chord under it
   *  actually sounds, not at the top of the round. */
  get carRevealedSlots(): number {
    return CarMode.revealedSlotsAt(this.carRound, this.currentBar, this.progResolved.length);
  }

  /** Is slot `i` showing its function — either the schedule reached it, or you tapped it
   *  to peek early? */
  carSlotRevealed(i: number): boolean {
    return i < this.carRevealedSlots || this.carTappedSlots.has(i);
  }

  /** TAP a slot: hear its chord again — the same cached voicing the exercise plays.
   *  Deliberately leaves `currentBar` alone: the schedule's reveals read the playhead, so
   *  moving it would uncover slots. */
  playCarSlot(i: number) {
    if (i < 0 || i >= this.progResolved.length) return;
    this.ensureProgShapes();
    const sr = this.deps.audio.sampleRate;
    this.deps.audio.cutReverb();
    this.soundBar(i, ChordTiming.sustainMillis(ChordTiming.barFrames(Math.max(this.progBpm, 10), sr), sr));
  }

  /** DOUBLE-TAP a slot to peek at its function before the schedule gets there. Doing it
   *  again hides it, so a stray thumb is undoable; a slot the schedule has already
   *  revealed stays revealed — that answer is spent. */
  toggleCarSlot(i: number) {
    if (i < 0 || i >= this.progResolved.length || i < this.carRevealedSlots) return;
    if (this.carTappedSlots.has(i)) { this.carTappedSlots.delete(i); this.carSpokenSlots.delete(i); }
    else { this.carTappedSlots.add(i); this.speakCarSlot(i); }
    this.notify();
  }

  /** The big glanceable slot label: a Roman-numeral FUNCTION once revealed, else "?".
   *  Never a chord symbol and never the key — the drill is function recognition. */
  carSlotLabel(i: number): string {
    if (!this.carSlotRevealed(i)) return "?";
    return this.barRoman(i) || "—";
  }

  /** "(minor)" / "(major)" for a revealed slot whose Roman reads the same in both keys
   *  — the V family. Empty otherwise. Car mode never shows the key, so a bare "V" is
   *  even more ambiguous here than on the challenge pad, where this marker was added
   *  (v2.69.2). Rendered as a small second line so it can't crowd the big label. */
  carSlotTag(i: number): string {
    if (!this.carSlotRevealed(i)) return "";
    const roman = this.barRoman(i);
    if (!roman || !romanIsModeAmbiguous(roman)) return "";
    // Advanced/circle progressions carry no dominantBars (progProgression is null), so
    // fall back to the progression's own tonic mode — otherwise the Andalusian Cadence's
    // minor V reads "(major)". Diatonic keeps the challenge's per-bar predicate.
    const minorReading = this.progProgression
      ? this.challengeBarIsDominant(i)
      : this.progMode === TrainingMode.Minor;
    return romanModeTag(minorReading);
  }

  /** Longest Roman label in the CURRENT progression (min 1). The car view sizes every
   *  slot off this, not off each label, so the type stays put as reveals come in — and
   *  so an "Imaj13" at the extended level is scaled to fit instead of being clipped. */
  get carLongestLabel(): number {
    return Math.max(1, ...this.progResolved.map((_, i) => this.barRoman(i).length));
  }

  /** Seconds one exercise takes at the current tempo, for the on-screen estimate. */
  get carExerciseSeconds(): number {
    const slots = this.progResolved.length || 4;
    return Math.trunc((CarMode.exerciseMs(this.progBpm, slots) + CarMode.GAP_MS) / 1000);
  }

  /** The progression-view state car mode borrows and must give back. Drawing an exercise
   *  overwrites the LIVE progression, and challenge grading reads that live progression
   *  (`challengeBarCorrect`) rather than `challengeLog` — so without this, running one
   *  car exercise mid-challenge and returning would score your remaining bars against
   *  the car-mode progression. The guess arrays themselves were never the problem. */
  private carSaved: {
    prog: Progression | null; resolved: ResolvedChord[]; key: PitchClass; mode: TrainingMode;
    transpose: number; advProg: NamedProgression | null; advRevealed: boolean;
    barRevealed: Set<number>; keyRevealed: boolean; modeRevealed: boolean;
    currentBar: number; hasGenerated: boolean; progressionCount: number;
  } | null = null;

  enterCarMode() {
    // Borrow the progression view, remembering everything an exercise will clobber.
    this.carSaved = {
      prog: this.progProgression, resolved: this.progResolved, key: this.progKey,
      mode: this.progMode, transpose: this.progTranspose, advProg: this.advProg,
      advRevealed: this.advRevealed, barRevealed: new Set(this.progBarRevealed),
      keyRevealed: this.keyRevealed, modeRevealed: this.modeRevealed,
      currentBar: this.currentBar, hasGenerated: this.hasGenerated,
      progressionCount: this.progressionCount,
    };
    this.earMode = EarMode.Car;
    this.carPhase = CarPhase.Idle;
    this.carRound = 0;
    this.carExerciseCount = 0;
    this.carTappedSlots.clear();
    this.carHistory = [];
    this.stopLoop();
    this.notify();
  }

  exitCarMode() {
    this.stopCarExercise();
    const sv = this.carSaved;
    if (sv) {
      this.progProgression = sv.prog;
      this.progResolved = sv.resolved;
      this.progKey = sv.key;
      this.progMode = sv.mode;
      this.progTranspose = sv.transpose;
      this.advProg = sv.advProg;
      this.advRevealed = sv.advRevealed;
      this.progBarRevealed = sv.barRevealed;
      this.keyRevealed = sv.keyRevealed;
      this.modeRevealed = sv.modeRevealed;
      this.currentBar = sv.currentBar;
      this.hasGenerated = sv.hasGenerated;
      // Car exercises are not practice: they must not inflate the practice counter.
      this.progressionCount = sv.progressionCount;
      this.carSaved = null;
    }
    this.earMode = EarMode.Challenge;
    this.notify();
  }

  /** Exercises already driven past this session, for ← Prev (car mode never touches the
   *  practice history — that one belongs to the progression view it borrowed). */
  private carHistory: {
    prog: Progression | null; advProg: NamedProgression | null; key: PitchClass;
    mode: TrainingMode; resolved: ResolvedChord[];
  }[] = [];
  get canGoPrevCar(): boolean { return this.carHistory.length > 0; }

  /** Back to the previous exercise — the SAME chords in the same key (and so the same
   *  cached voicing), replayed from the lead-in. */
  previousCarExercise() {
    const snap = this.carHistory.pop();
    if (!snap) return;
    this.stopLoop();
    this.progProgression = snap.prog;
    this.advProg = snap.advProg;
    this.progKey = snap.key;
    this.progMode = snap.mode;
    this.progResolved = snap.resolved;
    this.progTranspose = 0;
    this.carExerciseCount = Math.max(1, this.carExerciseCount - 1);
    this.beginCarExercise(false, true);
  }

  startCarExercise() { this.beginCarExercise(true, true); }
  replayCarExercise() { this.beginCarExercise(false, true); }
  setCarAutoAdvance(v: boolean) { this.carAutoAdvance = v; this.notify(); }

  setCarSpeakChords(v: boolean) {
    this.carSpeakChords = v;
    if (!v) this.deps.speak?.("", 0);   // empty = stop, so a label in flight is cut off
    this.notify();
  }

  /** Set the spoken-label level. */
  setCarSpeechVolume(v: number) {
    this.carSpeechVolume = CarMode.clampSpeechVolume(v);
    this.notify();
  }

  /** Speak a sample label at the current level — the slider's "how loud is that?", so it
   *  can be set by ear without waiting for the next chord to come round. */
  previewCarSpeech() {
    this.deps.speak?.(CarMode.speechFor(this.progResolved[0]?.romanLabel ?? "IV"), this.carSpeechVolume);
  }

  /** Voice slot `i`'s function, once per exercise. Called the instant the slot becomes
   *  readable — by the schedule as the playhead lands on it, or by a tap-to-peek — so the
   *  word and the chord arrive together, which is the whole point of the drill. Silent
   *  while the slot still reads "?". */
  private speakCarSlot(i: number): void {
    if (!this.carSpeakChords || !this.carSlotRevealed(i)) return;
    if (this.carSpokenSlots.has(i)) return;
    const roman = this.barRoman(i);
    if (!roman) return;
    this.carSpokenSlots.add(i);
    this.deps.speak?.(CarMode.speechFor(roman), this.carSpeechVolume);
  }

  stopCarExercise() {
    this.stopLoop();          // bumps carToken → the driver unwinds at its next check
    this.carPhase = CarPhase.Idle;
    this.deps.speak?.("", 0); // a label still in flight would name a bar nothing is playing
    this.notify();
  }

  private cachedCarBeep(): Float32Array {
    const sr = this.deps.audio.sampleRate;
    if (!this.carBeep || this.carBeepRate !== sr) {
      this.carBeep = renderCueBeep(CarMode.BEEP_HZ, CarMode.BEEP_MS, sr, CarMode.BEEP_PEAK, CarMode.BEEP_ATTACK_MS);
      this.carBeepRate = sr;
    }
    return this.carBeep;
  }

  /** Draw (or keep) a progression and run one exercise.
   *  `cancelExisting` is FALSE only on the auto-advance chain, which is called from
   *  inside the driver — cancelling there would bump the token out from under the
   *  still-executing frame that made the call. */
  private beginCarExercise(draw: boolean, cancelExisting: boolean) {
    if (cancelExisting) this.stopLoop();
    else this.deps.audio.stop();
    if (draw) {
      if (this.carExerciseCount > 0 && this.progResolved.length > 0) {
        this.carHistory.push({
          prog: this.progProgression, advProg: this.advProg, key: this.progKey,
          mode: this.progMode, resolved: this.progResolved,
        });
        while (this.carHistory.length > 20) this.carHistory.shift();
      }
      if (this.specialProgMode) this.nextAdvancedProgression();
      else this.nextProgression();
      this.carExerciseCount++;
    }
    this.carRound = 0;
    this.carTappedSlots.clear();   // a peek belongs to ONE exercise
    this.carSpokenSlots.clear();
    this.carPhase = CarPhase.Beeps;
    this.isLooping = true;      // keeps the playhead + "is playing" chrome truthful
    this.notify();
    this.carToken++;
    void this.runCarExercise(this.carToken);
  }

  private carCancelled(token: number): boolean {
    return token !== this.carToken || this.earMode !== EarMode.Car;
  }

  private async runCarExercise(token: number): Promise<void> {
    this.ensureProgShapes();
    const slots = this.progResolved.length;
    if (slots === 0) { this.carPhase = CarPhase.Idle; this.isLooping = false; this.notify(); return; }

    // ONE sequence on the audio clock (C5, CarSchedule): the three lead-in beeps and every
    // chord are sequencer steps, so chord 1 lands exactly one gap after beep 3 (both
    // sample-scheduled) and no bar drifts. Every cue checks the token, so a Stop can
    // never stamp carRound/carPhase afterwards (a stale reveal).
    const beep = this.cachedCarBeep();
    const audio = this.deps.audio;
    const sr = audio.sampleRate;
    const live = () => !this.carCancelled(token);
    let roundLen = 0;
    let roundSustain = 0;
    const endCue: CarStep = { kind: "end" };
    const source = new ScriptSource<SeqAction, CarStep>(endCue, (index) => {
      const st = CarSchedule.stepAt(index, slots);
      if (st.kind === "beep") {
        return { lengthFrames: ChordTiming.msFrames(CarMode.BEEP_GAP_MS, sr), events: [(when: number) => audio.playSamples(beep, 0.9, when)], cue: null };
      }
      if (st.kind === "end") return null;
      // Re-read the tempo each round so a BPM edit applies from the next round.
      if (st.slot === 0 || roundLen <= 0) {
        roundLen = ChordTiming.barFrames(Math.max(this.progBpm, 10), sr);
        roundSustain = ChordTiming.sustainMillis(roundLen, sr);
      }
      const sustain = roundSustain;
      return {
        lengthFrames: roundLen,
        // the SAME voicing path the looper uses
        events: [(when: number) => { if (live()) { audio.cutReverb(when); this.playBarAt(st.slot, sustain, when); } }],
        cue: st,
      };
    });
    const ended = await new Promise<boolean>((resolveRaw) => {
      let settled = false;
      const resolve = (v: boolean) => { if (!settled) { settled = true; resolveRaw(v); } };
      runActionSequencer(audio, source, {
        playing: live,
        onCue: (st) => {
          if (st.kind !== "bar") return;
          this.carRound = st.round;          // round 1 → 0 revealed … round 5 → 4 revealed
          this.carPhase = CarPhase.Playing;
          this.currentBar = st.slot;
          this.showBarShape(st.slot);
          // AFTER currentBar moves: carSlotRevealed reads the playhead, so the schedule
          // has only just uncovered this slot. Spoken over the chord, not instead of it.
          this.speakCarSlot(st.slot);
          this.notify();
        },
        onFinished: () => resolve(true),
      });
      // A stop/cancel ends the run without onFinished: poll the token so the promise settles.
      const poll = () => { if (settled) return; if (!live()) resolve(false); else setTimeout(poll, 100); };
      setTimeout(poll, 100);
    });
    if (!ended || this.carCancelled(token)) return;   // a Stop in the last bar must not reveal all
    this.carRound = CarMode.ROUNDS;      // keep the full reveal on screen
    this.carPhase = CarPhase.Between;
    this.isLooping = false;
    this.currentPlayingShape = null;
    this.notify();
    if (!this.carAutoAdvance) return;
    await sleep(CarMode.GAP_MS);         // silent self-assessment gap
    if (this.carCancelled(token)) return;
    this.beginCarExercise(true, false);  // chain — see the comment on beginCarExercise
  }

  // ← Previous history for the advanced/circle practice view (mirrors the diatonic one).
  private advHistory: { np: NamedProgression; key: PitchClass; resolved: ResolvedChord[] }[] = [];
  get canGoPrevAdvanced(): boolean { return this.advHistory.length > 0; }

  /** Restore the previously generated advanced/circle practice progression. */
  previousAdvancedProgression() {
    const snap = this.advHistory.pop();
    if (!snap) return;
    this.advProg = snap.np;
    this.progKey = snap.key;
    this.progMode = snap.np.tonicMode;
    this.progProgression = null;
    this.progResolved = snap.resolved;
    this.progTranspose = 0;
    this.advRevealed = false;
    if (this.isLooping) { this.stopLoop(); this.startLoop(); }
    this.notify();
  }

  nextAdvancedProgression() {
    // Record the outgoing progression for ← Prev (practice only; cap the stack).
    if (this.earMode === EarMode.Practice && this.advProg) {
      this.advHistory.push({ np: this.advProg, key: this.progKey, resolved: this.progResolved });
      while (this.advHistory.length > 20) this.advHistory.shift();
    }
    const np = this.circleMode ? randomCircleOfFifths(this.rng)
      : this.advCategory === "sus" ? randomSus(this.rng)
      : this.advCategory === "advanced2" ? randomAdvanced2(this.rng)
      : randomAdvanced(this.rng);
    const key = this.fixedKey ?? this.rng.int(12);
    this.advProg = np;
    this.progKey = key;
    this.progMode = np.tonicMode;
    this.progProgression = null;
    this.progResolved = resolveNamed(np, key);
    this.progTranspose = 0;
    this.advRevealed = false;
    this.hasGenerated = true;
    // In a CHALLENGE the loop always stops on a new progression — you play each
    // question explicitly. Practice keeps looping so you can browse hands-free.
    // Challenge AND Car stop; only Practice carries a running loop over.
    if (this.earMode !== EarMode.Practice) this.stopLoop();
    else if (this.isLooping) { this.stopLoop(); this.startLoop(); }
    this.notify();
  }
  toggleAdvReveal() { this.advRevealed = !this.advRevealed; this.notify(); }

  advChallengeTotal = 10;
  advChActive = false;
  advChIndex = 0;
  advChScore = 0;
  advChMarked = false;

  // No startLoop() here — the first question is played on demand like every other
  // one, matching the diatonic challenge.
  startAdvChallenge() { this.advChActive = true; this.advChIndex = 0; this.advChScore = 0; this.advChMarked = false; this.nextAdvancedProgression(); }
  markAdv(correct: boolean) {
    if (!this.advChActive || this.advChMarked) return;
    this.advChMarked = true; this.advRevealed = true;
    if (correct) this.advChScore++;
    this.notify();
  }
  advanceAdvChallenge() {
    if (!this.advChActive) return;
    if (this.advChIndex >= this.advChallengeTotal - 1) { this.advChIndex = this.advChallengeTotal; this.stopLoop(); this.notify(); return; }
    this.advChIndex++; this.advChMarked = false; this.nextAdvancedProgression();
  }
  exitAdvChallenge() { this.advChActive = false; this.advChIndex = 0; this.stopLoop(); this.notify(); }
  /** Header ↻ for the advanced challenge: hide the current answer again (unless it's
   *  already been marked) and stop — same progression, not a new challenge. */
  restartAdvQuestion() {
    if (!this.advChActive || this.advChIndex >= this.advChallengeTotal) return;
    if (!this.advChMarked) this.advRevealed = false;
    this.stopLoop();
    this.notify();
  }

  // ---------- Inversions ----------

  invPalette = ["", "m", "sus2", "sus4", "aug", "dim", "7", "maj7", "m7", "m7b5", "dim7", "6", "m6", "9", "maj9", "m9"];
  invAllowed = new Set<string>(["", "m", "7"]);
  invRoot: PitchClass = 0;
  invQuality = "";
  invInversion = 0;
  invRevealed = false;
  invGuess: number | null = null;
  invStarted = false;
  invPlaying = false;
  invShowFretboard = false;
  private invToken = 0;
  private invHistory: [PitchClass, string, number][] = [];
  private invHistIndex = -1;
  get invHasPrev(): boolean { return this.invHistIndex > 0; }
  get invHasNext(): boolean { return this.invHistIndex >= 0 && this.invHistIndex < this.invHistory.length - 1; }

  toggleInvAllowed(sym: string) {
    if (this.invAllowed.has(sym)) this.invAllowed.delete(sym); else this.invAllowed.add(sym);
    this.notify();
  }
  invCount(): number { return quizInvCount(this.invQuality); }
  /** The current guess is right: exact, or any inversion of a symmetric chord (aug,
   *  dim7 — every inversion sounds the same). False with no guess. */
  get invGuessCorrect(): boolean { return quizInversionGuessCorrect(this.invGuess, this.invQuality, this.invInversion); }
  private invMidis(inversion: number): number[] {
    const q = QUALITIES.get(this.invQuality);
    if (!q) return [];
    return inversionMidis(52 + this.invRoot, q, inversion);
  }
  newInversion() {
    this.drawInversionQuestion();
    this.playInversion();
  }

  private drawInversionQuestion() {
    const draw = quizDrawInversion(this.invAllowed, this.rng);
    this.invQuality = draw.quality;
    this.invRoot = draw.root;
    this.invInversion = draw.inversion;
    this.invRevealed = false; this.invGuess = null; this.invStarted = true;
    this.invHistIndex = quizPushHistory(this.invHistory, this.invHistIndex, [this.invRoot, this.invQuality, this.invInversion]);
  }
  inversionPrev() {
    if (!this.invHasPrev) return;
    this.invHistIndex--;
    [this.invRoot, this.invQuality, this.invInversion] = this.invHistory[this.invHistIndex];
    this.invRevealed = false; this.invGuess = null;
    this.playInversion(); this.notify();
  }
  inversionNext() {
    if (!this.invHasNext) return;
    this.invHistIndex++;
    [this.invRoot, this.invQuality, this.invInversion] = this.invHistory[this.invHistIndex];
    this.invRevealed = false; this.invGuess = null;
    this.playInversion(); this.notify();
  }
  setInvShowFretboard(v: boolean) { this.invShowFretboard = v; this.notify(); }
  playInversion() {
    const midis = this.invMidis(this.invInversion);
    if (midis.length === 0) return;
    this.invToken++;
    // D6: two synchronous engine calls — no async wrapper.
    this.deps.audio.chokeChords();
    this.deps.audio.playChord(midis, this.deps.strumProvider(), this.deps.sustainProvider(), Timbres.Clarity);
    this.invPlaying = false;
    this.notify();
  }
  auditionInversion(k: number) {
    const midis = this.invMidis(k);
    if (midis.length === 0) return;
    this.deps.audio.chokeChords();
    this.deps.audio.playChord(midis, this.deps.strumProvider(), this.deps.sustainProvider(), Timbres.Clarity);
  }
  setInvGuess(k: number) { this.invGuess = k; this.auditionInversion(k); this.notify(); }
  toggleInvReveal() { this.invRevealed = !this.invRevealed; this.notify(); }

  invChallengeTotal = 10;
  invChActive = false;
  invChIndex = 0;
  invChScore = 0;
  invChAnswered = false;

  startInvChallenge() { this.invChActive = true; this.invChIndex = 0; this.invChScore = 0; this.invChAnswered = false; this.markChallengeStart("inversions"); this.newInversion(); }
  submitInvGuess() {
    if (!this.invChActive || this.invChAnswered) return;
    if (this.invGuess == null) return;
    this.invChAnswered = true; this.invRevealed = true;
    if (this.invGuessCorrect) this.invChScore++;
    this.notify();
  }
  advanceInvChallenge() {
    if (!this.invChActive) return;
    if (this.invChIndex >= this.invChallengeTotal - 1) { this.invChIndex = this.invChallengeTotal; this.reportChallengeDone("inversions", this.invChScore, this.invChallengeTotal); this.notify(); return; }
    this.markElapsed("inversions");
    this.invChIndex++; this.invChAnswered = false; this.newInversion();
  }
  exitInvChallenge() { this.invChActive = false; this.invChIndex = 0; this.notify(); }

  // ---------- Aug vs Dim ----------

  augDimPalette = ["aug", "dim", "dim7", "m7b5", "7#5", "maj7#5"];
  augDimAllowed = new Set<string>(["aug", "dim"]);
  adRoot: PitchClass = 0;
  adQuality = "aug";
  adRevealed = false;
  adGuess: string | null = null;
  adStarted = false;
  adShowFretboard = false;
  private adToken = 0;
  // Drawn-chord history so Prev/Next revisit chords without re-randomizing (#1).
  private adHistory: [PitchClass, string][] = [];
  private adHistIndex = -1;
  get adHasPrev(): boolean { return this.adHistIndex > 0; }
  get adHasNext(): boolean { return this.adHistIndex >= 0 && this.adHistIndex < this.adHistory.length - 1; }

  toggleAugDimAllowed(sym: string) {
    if (this.augDimAllowed.has(sym)) this.augDimAllowed.delete(sym); else this.augDimAllowed.add(sym);
    this.notify();
  }
  augDimFamily(sym: string): string { return quizAugDimFamily(sym); }
  private adMidis(quality: string): number[] { return quizQualityMidis(this.adRoot, quality); }
  newAugDim() {
    this.drawAugDimQuestion();
    this.playAugDim();
    this.notify();   // re-render so the reveal card + fretboard refresh to the new chord
  }

  private drawAugDimQuestion() {
    const [root, quality] = quizDrawAugDim(this.augDimAllowed, this.rng);
    this.adQuality = quality;
    this.adRoot = root;
    this.adRevealed = false; this.adGuess = null; this.adStarted = true;
    this.adHistIndex = quizPushHistory(this.adHistory, this.adHistIndex, [this.adRoot, this.adQuality]);
  }
  augDimPrev() {
    if (!this.adHasPrev) return;
    this.adHistIndex--;
    [this.adRoot, this.adQuality] = this.adHistory[this.adHistIndex];
    this.adRevealed = false; this.adGuess = null;
    this.playAugDim(); this.notify();
  }
  augDimNext() {
    if (!this.adHasNext) return;
    this.adHistIndex++;
    [this.adRoot, this.adQuality] = this.adHistory[this.adHistIndex];
    this.adRevealed = false; this.adGuess = null;
    this.playAugDim(); this.notify();
  }
  setAdShowFretboard(v: boolean) { this.adShowFretboard = v; this.notify(); }
  playAugDim() {
    const midis = this.adMidis(this.adQuality);
    if (midis.length === 0) return;
    this.adToken++;
    this.deps.audio.chokeChords();
    this.deps.audio.playChord(midis, this.deps.strumProvider(), this.deps.sustainProvider(), Timbres.Clarity);
  }
  auditionAugDim(sym: string) {
    const midis = this.adMidis(sym);
    if (midis.length === 0) return;
    this.deps.audio.chokeChords();
    this.deps.audio.playChord(midis, this.deps.strumProvider(), this.deps.sustainProvider(), Timbres.Clarity);
  }
  setAdGuess(sym: string) { this.adGuess = sym; this.auditionAugDim(sym); this.notify(); }
  toggleAugDimReveal() { this.adRevealed = !this.adRevealed; this.notify(); }

  augDimChallengeTotal = 10;
  adChActive = false;
  adChIndex = 0;
  adChScore = 0;
  adChAnswered = false;

  startAugDimChallenge() { this.adChActive = true; this.adChIndex = 0; this.adChScore = 0; this.adChAnswered = false; this.markChallengeStart("augdim"); this.newAugDim(); }
  submitAugDimGuess() {
    if (!this.adChActive || this.adChAnswered) return;
    if (this.adGuess == null) return;
    this.adChAnswered = true; this.adRevealed = true;
    if (this.adGuess === this.adQuality) this.adChScore++;
    this.notify();
  }
  advanceAugDimChallenge() {
    if (!this.adChActive) return;
    if (this.adChIndex >= this.augDimChallengeTotal - 1) { this.adChIndex = this.augDimChallengeTotal; this.reportChallengeDone("augdim", this.adChScore, this.augDimChallengeTotal); this.notify(); return; }
    this.markElapsed("augdim");
    this.adChIndex++; this.adChAnswered = false; this.newAugDim();
  }
  exitAugDimChallenge() { this.adChActive = false; this.adChIndex = 0; this.notify(); }

  // ---------- #6 Interval identification ----------

  intervalChallengeTotal = 10;
  intervalKey: PitchClass = 0;
  /** Net semitones the interval key has been transposed from C. */
  intervalTransposeSteps = 0;
  intervalDirection = IntervalDirection.Descending;
  /** Play the I–V–I cadence before the first question and on every key change. Off by
   *  default: a bare tonic is enough reference for interval work. */
  intervalCadence = false;
  setIntervalCadence(v: boolean) { this.intervalCadence = v; this.notify(); }
  /** Chromatic draw may ask a unison (off by default — it is a giveaway). */
  intervalIncludeUnison = false;
  setIntervalIncludeUnison(v: boolean) { this.intervalIncludeUnison = v; this.notify(); }
  intervalChActive = false;
  intervalChIndex = 0;
  intervalChScore = 0;
  intervalChAnswered = false;
  intervalSemitones = 0;
  intervalAscending = true;
  intervalGuess: number | null = null;
  intervalPlaying = false;
  private intervalToken = 0;

  intervalTonicMidi(): number { return quizIntervalTonicMidi(this.intervalKey); }

  setIntervalDirection(d: IntervalDirection) { this.intervalDirection = d; this.notify(); }
  /** Draw from the key's scale degrees (default) or from all 13 chromatic intervals. */
  intervalSource = IntervalSource.Diatonic;
  setIntervalSource(v: IntervalSource) { this.intervalSource = v; this.notify(); }
  /** Scale the diatonic draw uses — also picks the I–V–I vs i–V–i cadence. */
  intervalMode = TrainingMode.Major;
  /** Draw from major AND minor together: 3 and ♭3, 6 and ♭6, 7 and ♭7. */
  intervalBoth = true;
  /** Target STEPS (semitones above the tonic, 0..12) the diatonic draw may pick. All have a
   *  box; the unison, half step and tritone are off by default. */
  intervalSteps = new Set<number>(INTERVAL_DEFAULT_STEPS);
  /** Choose the scale (null = both): switches on exactly that scale's boxes. Any other box
   *  can then be added. Choosing the current scale again changes nothing. */
  chooseIntervalScale(mode: TrainingMode | null) {
    if (mode === null ? this.intervalBoth : !this.intervalBoth && mode === this.intervalMode) return;
    this.intervalBoth = mode === null;
    if (mode !== null) this.intervalMode = mode;
    this.intervalSteps = intervalScaleSteps(this.intervalMode, this.intervalBoth);
    this.notify();
  }
  private get intervalActiveSteps(): Set<number> {
    return quizIntervalActiveSteps(this.intervalSteps, intervalScaleSteps(this.intervalMode, this.intervalBoth));
  }
  /** In Both, the scale the current question's cadence is played in. */
  private intervalQuestionMode: TrainingMode = TrainingMode.Major;
  /** Show a fretboard under the question with every tonic marked, to try it by hand. */
  intervalShowFretboard = false;
  setIntervalShowFretboard(v: boolean) { this.intervalShowFretboard = v; this.notify(); }
  /** Scale step the current diatonic question targets (null in chromatic mode). */
  intervalStep: number | null = null;

  /** Mode the key is heard in: the chosen scale when diatonic, else major. */
  get intervalKeyMode(): TrainingMode {
    if (this.intervalSource !== IntervalSource.Diatonic) return TrainingMode.Major;
    return this.intervalBoth ? this.intervalQuestionMode : this.intervalMode;
  }

  /** Switch a step box on/off; the last box left on stays on. */
  toggleIntervalStep(step: number) {
    const next = new Set(this.intervalSteps);
    if (next.has(step)) next.delete(step); else next.add(step);
    if (next.size > 0) this.intervalSteps = next;
    this.notify();
  }

  /** Draw questions ONLY from the saved interval misses (weighted most-missed first), in
   *  the direction each was missed. Falls back to the normal draw while there are none. */
  intervalFromMisses = false;
  setIntervalFromMisses(v: boolean) { this.intervalFromMisses = v; this.notify(); }
  /** How many interval misses are saved (for the toggle's label). */
  get intervalMissCount(): number { return this.deps.intervalMissesProvider?.().length ?? 0; }
  /** The misses draw is live: the toggle is on AND there is something to draw. */
  private get intervalMissDrawActive(): boolean { return this.intervalFromMisses && this.intervalMissCount > 0; }

  /** The answer chips: every chromatic interval, or only what the diatonic draw can produce.
   *  The misses draw can ask any interval, so it offers the full chromatic set. */
  intervalAnswerChoices(): IntervalChoice[] {
    if (this.intervalSource === IntervalSource.Chromatic || this.intervalMissDrawActive)
      return INTERVAL_CHOICES.filter((c) => this.intervalIncludeUnison || c.semitones > 0);
    return intervalStepAnswerSet(this.intervalActiveSteps, this.intervalDirection)
      .map((st) => intervalChoiceFor(st));
  }

  /** I–V–I in major, i–V–i (harmonic-minor dominant) in minor. Stops early once
   *  `token` is stale; returns false in that case. */
  private async playIntervalCadenceInline(token: number): Promise<boolean> {
    const mode = this.intervalKeyMode;
    for (const deg of [1, 5, 1]) {
      if (token !== this.intervalToken) return false;
      const root = degreeRoot(this.intervalKey, deg, mode);
      const q = (mode === TrainingMode.Major ? EarTrainingDegrees(mode).get(deg)?.triadQuality
        : deg === 5 ? MINOR_DOMINANT.triadQuality
        : EarTrainingDegrees(mode).get(deg)?.triadQuality) ?? "";
      this.playSymbolOnce(spellPc(root) + q, 600);
      await sleep(650);
    }
    return true;
  }
  /** Harmonic mode: sound tonic + target TOGETHER (else melodic). */
  intervalHarmonic = false;
  setIntervalHarmonic(v: boolean) { this.intervalHarmonic = v; this.notify(); }
  /** A new random key for every question (default); off = stay in `intervalKey`. */
  intervalRandomKey = true;
  setIntervalRandomKey(v: boolean) { this.intervalRandomKey = v; this.notify(); }

  /** Sound tonic and target — one after the other, or together when `harmonic` — with
   *  the short, soft, dry Timbres.Soft so the two pitches stay distinct. Stops early
   *  once `live()` turns false. */
  private async soundInterval(tonic: number, target: number, harmonic: boolean, live: () => boolean = () => true): Promise<void> {
    const a = this.deps.audio;
    if (harmonic) {
      a.playChord([tonic, target], 0, 1000, Timbres.Soft);
      await sleep(1050);
      return;
    }
    a.playNote(tonic, INTERVAL_NOTE_MS, Timbres.Soft);
    await sleep(650);
    if (!live()) return;
    a.playNote(target, INTERVAL_NOTE_MS, Timbres.Soft);
    await sleep(650);
  }

  private intervalTargetMidiFor(semitones: number = this.intervalSemitones): number {
    return intervalTargetMidi(this.intervalTonicMidi(), semitones, this.intervalAscending);
  }

  /** Run one interval-trainer sound job, cancelling whatever was playing. */
  private launchIntervalSound(job: (live: () => boolean) => Promise<void>) {
    this.intervalToken++;
    const token = this.intervalToken;
    const live = () => token === this.intervalToken;
    this.intervalPlaying = true;
    this.notify();
    this.deps.audio.chokeChords();
    void (async () => {
      try { await job(live); } finally {
        if (live()) { this.intervalPlaying = false; this.notify(); }
      }
    })();
  }

  intervalTranspose(n: number) {
    this.intervalKey = ((this.intervalKey + n) % 12 + 12) % 12;
    this.intervalTransposeSteps += n;
    this.notify();
    if (!this.intervalChActive) return;
    if (this.intervalCadence) this.playIntervalTonicCadence(); else this.playIntervalQuestion();
  }

  playIntervalTonicCadence() {
    this.launchIntervalSound(async () => { await this.playIntervalCadenceInline(this.intervalToken); });
  }

  /** Re-sound just the tonic (the reference). */
  playIntervalTonic() {
    this.launchIntervalSound(async () => {
      this.deps.audio.playNote(this.intervalTonicMidi(), INTERVAL_NOTE_MS, Timbres.Soft);
      await sleep(INTERVAL_NOTE_MS);
    });
  }

  /** Sound only the question's second note, without the tonic. */
  playIntervalTarget() {
    this.launchIntervalSound(async () => {
      this.deps.audio.playNote(this.intervalTargetMidiFor(), INTERVAL_NOTE_MS, Timbres.Soft);
      await sleep(INTERVAL_NOTE_MS);
    });
  }

  /** Sound tonic and target together, whatever the playback setting. */
  playIntervalTogether() {
    this.launchIntervalSound((live) => this.soundInterval(this.intervalTonicMidi(), this.intervalTargetMidiFor(), true, live));
  }

  // ---------- Interval REFERENCE playback (Theory tab / song-refs sheet) ----------
  // Independent of the challenge's key and harmonic settings: a fixed C4 base so
  // every row sounds alike. Plays the leap melodically, then both notes together,
  // because the stacked version is what makes the interval's colour unmistakable.

  /** Which reference row is currently sounding (for the ▶/■ button), or null. */
  intervalPreviewId: string | null = null;
  private intervalPreviewToken = 0;

  /** Play a song's few-note melody snippet (see `melodyNotes`); shares the ▶/■ state
   *  with `playIntervalPreview`, so starting one stops the other. */
  /** With `anchorMidi`, the snippet's leap of `semitones` (`ascending`) starts on that
   *  note — the trainer plays songs on the pitches of the question just asked. */
  playMelodySnippet(id: string, melody: string, semitones = 0, ascending = true, anchorMidi: number | null = null) {
    this.intervalPreviewToken++;
    const token = this.intervalPreviewToken;
    this.intervalPreviewId = id;
    this.notify();
    void (async () => {
      const live = () => token === this.intervalPreviewToken;
      this.deps.audio.chokeChords();
      const notes = anchorMidi === null ? melodyNotes(melody)
        : melodyNotesAnchored(melody, semitones, ascending, anchorMidi);
      for (const n of notes) {
        if (!live()) return;
        const ms = n.eighths * INTERVAL_EIGHTH_MS;
        // Gated just short of the next onset: detached, dry, no ring-over.
        this.deps.audio.playNote(n.midi, Math.max(60, ms * 0.9), Timbres.Soft);
        await sleep(ms);
      }
      await sleep(200);
      if (!live()) return;
      this.intervalPreviewId = null;
      this.notify();
    })();
  }

  /** `baseMidi` is the reference note: C4 on the Theory tab, the question's tonic in
   *  the trainer's overlays. */
  playIntervalPreview(id: string, semitones: number, ascending: boolean, baseMidi = 60) {
    this.intervalPreviewToken++;
    const token = this.intervalPreviewToken;
    this.intervalPreviewId = id;
    this.notify();
    void (async () => {
      const base = baseMidi;
      const target = ascending ? base + semitones : base - semitones;
      const live = () => token === this.intervalPreviewToken;
      this.deps.audio.chokeChords();   // start of a phrase
      await this.soundInterval(base, target, false, live);
      if (!live()) return;
      await sleep(150);
      if (!live()) return;
      await this.soundInterval(base, target, true, live);
      if (!live()) return;
      this.intervalPreviewId = null;
      this.notify();
    })();
  }

  stopIntervalPreview() {
    this.intervalPreviewToken++;
    this.intervalPreviewId = null;
    this.notify();
  }

  /** Play the current question: tonic then target (melodic), or both together (harmonic). */
  playIntervalQuestion() {
    this.launchIntervalSound((live) =>
      this.soundInterval(this.intervalTonicMidi(), this.intervalTargetMidiFor(), this.intervalHarmonic, live));
  }

  /** Semitones of the question before this one, so the next draw can avoid it. */
  private lastIntervalSemitones: number | null = null;

  /** Draw the next question. Returns true when the key changed (the cadence should
   *  re-anchor it before the question sounds). */
  private drawIntervalQuestion(): boolean {
    const oldKey = this.intervalKey;
    const oldMode = this.intervalKeyMode;
    if (this.intervalRandomKey) this.intervalKey = randomOtherKey(this.intervalKey, this.rng);
    const missStats = this.intervalFromMisses ? intervalMissStats(this.deps.intervalMissesProvider?.() ?? []) : [];
    const d = quizDrawInterval(this.intervalSource, this.intervalDirection, this.intervalActiveSteps,
      this.intervalIncludeUnison, missStats, this.lastIntervalSemitones, this.rng);
    this.intervalAscending = d.ascending;
    this.intervalSemitones = d.semitones;
    this.intervalStep = d.step;
    // Both: anchor the key in the scale the target belongs to (♭3 → minor, 3 → major);
    // a shared step (or the half step / tritone) keeps whichever scale the last question used.
    if (this.intervalBoth && d.step !== null) {
      const m = intervalStepMode(d.step);
      if (m !== null) this.intervalQuestionMode = m;
    }
    this.lastIntervalSemitones = d.semitones;
    this.intervalGuess = null;
    this.intervalChAnswered = false;
    return this.intervalKey !== oldKey || this.intervalKeyMode !== oldMode;
  }

  /** Every question of this challenge so far, index = intervalChIndex — kept so ‹ Prev
   *  can revisit one as it was. Mirrors Kotlin IntervalQ. */
  private intervalLog: QuizIntervalQuestion[] = [];

  /** Write the live question back into the log (keeping whether its miss was saved). */
  private saveIntervalQuestion(): void {
    const q: QuizIntervalQuestion = { key: this.intervalKey, questionMode: this.intervalQuestionMode, semitones: this.intervalSemitones,
      ascending: this.intervalAscending, step: this.intervalStep, guess: this.intervalGuess,
      answered: this.intervalChAnswered, missRecorded: this.intervalLog[this.intervalChIndex]?.missRecorded ?? false };
    if (this.intervalChIndex < this.intervalLog.length) this.intervalLog[this.intervalChIndex] = q; else this.intervalLog.push(q);
    this.intervalChScore = quizIntervalScore(this.intervalLog);
  }

  private applyIntervalQuestion(q: QuizIntervalQuestion): void {
    this.intervalKey = q.key; this.intervalQuestionMode = q.questionMode;
    this.intervalSemitones = q.semitones; this.intervalAscending = q.ascending; this.intervalStep = q.step;
    this.intervalGuess = q.guess; this.intervalChAnswered = q.answered;
  }

  /** Save the current question's miss on the device, once, if it was answered wrong. */
  private recordIntervalMissIfWrong(): void {
    const q = this.intervalLog[this.intervalChIndex];
    if (!q || !quizIntervalMissToRecord(q) || q.guess === null) return;
    this.deps.onIntervalMiss?.({ asked: q.semitones, ascending: q.ascending, guess: q.guess,
      tonicMidi: this.intervalTonicMidi(), dateMillis: Date.now() });
    q.missRecorded = true;
  }

  /** ‹ Prev is possible from the 2nd question on (not on the score screen). */
  get intervalCanGoBack(): boolean {
    return this.intervalChActive && this.intervalChIndex >= 1 && this.intervalChIndex < this.intervalChallengeTotal;
  }

  /** Back to the previous question, as it was (same key and notes, your answer kept). */
  previousIntervalQuestion(): void {
    if (!this.intervalCanGoBack) return;
    this.saveIntervalQuestion();
    this.intervalChIndex--;
    this.applyIntervalQuestion(this.intervalLog[this.intervalChIndex]);
    this.launchIntervalSound((live) =>
      this.soundInterval(this.intervalTonicMidi(), this.intervalTargetMidiFor(), this.intervalHarmonic, live));
    this.notify();
  }

  /** Misclick: take the answer back so the next tap counts as the answer instead. */
  changeIntervalAnswer(): void {
    if (!this.intervalChActive || !this.intervalChAnswered) return;
    this.intervalGuess = null;
    this.intervalChAnswered = false;
    this.saveIntervalQuestion();
    this.notify();
  }

  startIntervalChallenge() {
    this.intervalChActive = true; this.intervalChIndex = 0; this.intervalChScore = 0;
    this.markChallengeStart("intervals");
    this.intervalLog = [];
    this.drawIntervalQuestion();
    this.saveIntervalQuestion();
    // Anchor the key (when the cadence is on), then sound the first interval.
    this.launchIntervalSound(async (live) => {
      if (this.intervalCadence) {
        if (!(await this.playIntervalCadenceInline(this.intervalToken))) return;
        await sleep(300);
        if (!live()) return;
        this.deps.audio.chokeChords();   // the anchoring cadence must stop before the question
      }
      await this.soundInterval(this.intervalTonicMidi(), this.intervalTargetMidiFor(), this.intervalHarmonic, live);
    });
  }

  /** Tap an answer chip. The first tap of a question IS the answer (no Submit): it is
   *  graded at once. Every tap, before or after answering, sounds the chosen interval
   *  from this question's tonic in its direction, to compare with the real one. */
  chooseIntervalGuess(semitones: number) {
    if (!this.intervalChActive) return;
    if (!this.intervalChAnswered) {
      this.intervalGuess = semitones;
      this.intervalChAnswered = true;
      this.saveIntervalQuestion();
    }
    this.launchIntervalSound((live) =>
      this.soundInterval(this.intervalTonicMidi(), this.intervalTargetMidiFor(semitones), this.intervalHarmonic, live));
  }

  advanceIntervalChallenge() {
    if (!this.intervalChActive) return;
    this.saveIntervalQuestion();
    this.recordIntervalMissIfWrong();
    if (this.intervalChIndex >= this.intervalChallengeTotal - 1) { this.intervalChIndex = this.intervalChallengeTotal; this.reportChallengeDone("intervals", this.intervalChScore, this.intervalChallengeTotal); this.notify(); return; }
    this.markElapsed("intervals");
    this.intervalChIndex++;
    if (this.intervalChIndex < this.intervalLog.length) {
      // Forward again after ‹ Prev: the question as it was.
      this.applyIntervalQuestion(this.intervalLog[this.intervalChIndex]);
      this.launchIntervalSound((live) =>
        this.soundInterval(this.intervalTonicMidi(), this.intervalTargetMidiFor(), this.intervalHarmonic, live));
      this.notify();
      return;
    }
    const keyChanged = this.drawIntervalQuestion();
    this.saveIntervalQuestion();
    // A new key in diatonic mode is re-anchored by its cadence; a chromatic interval
    // needs no key, so it sounds straight away.
    this.launchIntervalSound(async (live) => {
      if (this.intervalCadence && keyChanged && this.intervalSource === IntervalSource.Diatonic) {
        if (!(await this.playIntervalCadenceInline(this.intervalToken))) return;
        await sleep(300);
        if (!live()) return;
        this.deps.audio.chokeChords();
      }
      await this.soundInterval(this.intervalTonicMidi(), this.intervalTargetMidiFor(), this.intervalHarmonic, live);
    });
  }

  exitIntervalChallenge() {
    if (this.intervalChActive && this.intervalChIndex < this.intervalChallengeTotal) { this.saveIntervalQuestion(); this.recordIntervalMissIfWrong(); }
    this.intervalChActive = false; this.intervalChIndex = 0; this.intervalChAnswered = false; this.notify(); }

  // ---------- shared playback helpers ----------

  private async playCadenceInline(token: number, mode: TrainingMode, key: PitchClass): Promise<void> {
    const map = EarTrainingDegrees(mode);
    for (const deg of [1, 5, 1]) {
      if (token !== this.flavorToken) return;
      const root = degreeRoot(key, deg, mode);
      this.playSymbolOnce(spellPc(root) + (map.get(deg)?.triadQuality ?? ""), 600);
      await sleep(650);
    }
  }

  private playSymbolOnce(symbol: string, sustainMs: number) {
    const parsed = parseChord(symbol);
    if (!parsed) return;
    const [root, q] = parsed;
    const tuning = this.deps.tuningProvider();
    const shapes = this.gen(VoicingStyle.Standard).shapesFor(root, q, tuning, DISPLAY_FRETS);
    const shape = eShapeOrFirst(shapes);
    if (!shape) return;
    const midis = shape.midis;
    if (midis.length === 0) return;
    this.deps.audio.chokeChords();      // one chord at a time — see playEarChord
    this.deps.audio.playChord(midis, this.deps.strumProvider(), sustainMs, Timbres.Clarity);
  }

  // ---------- Saved settings (restored on launch) ----------

  /** Every user-chosen ear-training setting as "key=value" lines — voicing, chord type,
   *  generator, tempo, interval options, toggles. ui.ts saves it whenever it changes.
   *  Questions, scores and other per-run state are deliberately NOT here.
   *  Mirror of Kotlin EarTrainingState.exportSettings (same keys). */
  exportSettings(): string {
    return encodeEarSettings({
      bools: new Map(this.settingBools.map(([k, get]) => [k, get()] as [string, boolean])),
      bpm: this.progBpm, carVolume: this.carSpeechVolume, level: this.chordTypeLevel,
      tab: this.progSubMode, source: this.challengeSource,
      intervalDirection: this.intervalDirection, intervalSource: this.intervalSource, intervalMode: this.intervalMode,
      advCategory: this.advCategory, fixedKey: this.fixedKey,
      flavorAllowed: this.flavorAllowed, invAllowed: this.invAllowed, augDimAllowed: this.augDimAllowed,
      intervalSteps: this.intervalSteps,
    });
  }

  /** The on/off settings: saved key, getter, setter — in EAR_SETTING_BOOL_KEYS order
   *  (restore applies them in that order). Checked against it at construction. */
  private readonly settingBools: ReadonlyArray<readonly [string, () => boolean, (v: boolean) => void]> = [
    ["shell", () => this.earShellVoicing, (v) => { this.earShellVoicing = v; }],
    ["mix", () => this.earMixAll, (v) => { this.earMixAll = v; }],
    ["harmMinor", () => this.earHarmonicMinor, (v) => { this.earHarmonicMinor = v; }],
    ["incMajor", () => this.includeMajor, (v) => { this.includeMajor = v; }],
    ["incMinor", () => this.includeMinor, (v) => { this.includeMinor = v; }],
    ["fret", () => this.showFretboard, (v) => { this.showFretboard = v; }],
    ["boostTonic", () => this.earBoostTonic, (v) => { this.earBoostTonic = v; }],
    ["follow", () => this.challengeFollowPlayhead, (v) => { this.challengeFollowPlayhead = v; }],
    ["showAnsMiss", () => this.challengeShowAnswerOnMiss, (v) => { this.challengeShowAnswerOnMiss = v; }],
    ["kbMinor", () => this.keyboardMinor, (v) => { this.keyboardMinor = v; }],
    ["flMajor", () => this.flavorIncludeMajor, (v) => { this.flavorIncludeMajor = v; }],
    ["flMinor", () => this.flavorIncludeMinor, (v) => { this.flavorIncludeMinor = v; }],
    ["flFret", () => this.flavorShowFretboard, (v) => { this.flavorShowFretboard = v; }],
    ["refChords", () => this.degreeRefChords, (v) => { this.degreeRefChords = v; }],
    ["carAuto", () => this.carAutoAdvance, (v) => { this.carAutoAdvance = v; }],
    ["carSpeak", () => this.carSpeakChords, (v) => { this.carSpeakChords = v; }],
    ["tapAudition", () => this.degreeKeyTapAuditions, (v) => { this.degreeKeyTapAuditions = v; }],
    ["lpCoach", () => this.auditionCoachSeen, (v) => { this.auditionCoachSeen = v; }],
    ["invFret", () => this.invShowFretboard, (v) => { this.invShowFretboard = v; }],
    ["adFret", () => this.adShowFretboard, (v) => { this.adShowFretboard = v; }],
    ["ivCadence", () => this.intervalCadence, (v) => { this.intervalCadence = v; }],
    ["ivUnison", () => this.intervalIncludeUnison, (v) => { this.intervalIncludeUnison = v; }],
    ["ivBoth", () => this.intervalBoth, (v) => { this.intervalBoth = v; }],
    ["ivFret", () => this.intervalShowFretboard, (v) => { this.intervalShowFretboard = v; }],
    ["ivMisses", () => this.intervalFromMisses, (v) => { this.intervalFromMisses = v; }],
    ["ivHarm", () => this.intervalHarmonic, (v) => { this.intervalHarmonic = v; }],
    ["ivRandKey", () => this.intervalRandomKey, (v) => { this.intervalRandomKey = v; }],
    ["adv", () => this.advancedMode, (v) => { this.advancedMode = v; }],
    ["circle", () => this.circleMode, (v) => { this.circleMode = v; }],
    ["iii", () => this.iiiFocusMode, (v) => { this.iiiFocusMode = v; }],
    ["t6", () => this.third6FocusMode, (v) => { this.third6FocusMode = v; }],
  ];

  /** Restore exportSettings() output. Unknown keys and bad values are ignored (each field
   *  keeps its default), so an older or newer saved string never breaks launch. */
  importSettings(raw: string) {
    const p = decodeEarSettings(raw);
    for (const [k, , set] of this.settingBools) { const v = p.bools.get(k); if (v !== undefined) set(v); }
    if (p.bpm !== null) this.progBpm = p.bpm;
    if (p.carVolume !== null) this.carSpeechVolume = p.carVolume;
    if (p.level !== null) this.chordTypeLevel = p.level;
    const tab = (Object.values(EarSubMode) as string[]).includes(p.tab ?? "") ? p.tab as EarSubMode : null;
    if (tab !== null) this.switchTab(tab);
    if (p.source === "generator" || p.source === "drill" || p.source === "trouble") this.challengeSource = p.source;
    if (p.intervalDirection !== null) this.intervalDirection = p.intervalDirection;
    if (p.intervalSource !== null) this.intervalSource = p.intervalSource;
    if (p.intervalMode !== null) this.intervalMode = p.intervalMode;
    if (p.advCategory === "advanced" || p.advCategory === "sus" || p.advCategory === "advanced2") this.advCategory = p.advCategory;
    if (p.fixedKeyPresent) this.fixedKey = p.fixedKey === null ? null : p.fixedKey as PitchClass;
    if (p.flavorAllowed !== null) this.flavorAllowed = p.flavorAllowed;
    if (p.invAllowed !== null) this.invAllowed = p.invAllowed;
    if (p.augDimAllowed !== null) this.augDimAllowed = p.augDimAllowed;
    if (p.intervalSteps !== null) this.intervalSteps = p.intervalSteps;
  }

  // ---------- Challenges in progress (restored on launch) ----------

  /** Every challenge in progress (encodeEarRuns text; "" = none), saved like the settings so
   *  closing the app does not lose the score. A finished challenge is not here: its result
   *  is already in the high-score table. Mirror of Kotlin EarTrainingState.exportRuns. */
  exportRuns(): string {
    const scores = new Map<string, ScoreRun>();
    const add = (kind: string, active: boolean, index: number, score: number, answered: boolean): void => {
      if (active && index < EAR_RUN_TOTAL) scores.set(kind, { index, score, answered, elapsedMs: this.kindElapsed.get(kind) ?? 0 });
    };
    add("note2chord", this.n2cChActive, this.n2cChIndex, this.n2cChScore, this.n2cChGuess !== null);
    add("flavor", this.flavorChActive, this.flavorChIndex, this.flavorChScore, this.flavorChAnswered);
    add("advanced", this.advChActive, this.advChIndex, this.advChScore, this.advChMarked);
    add("inversions", this.invChActive, this.invChIndex, this.invChScore, this.invChAnswered);
    add("augdim", this.adChActive, this.adChIndex, this.adChScore, this.adChAnswered);
    const runs: EarRuns = {
      progression: this.exportProgRun(),
      interval: this.intervalChActive && this.intervalChIndex < this.intervalChallengeTotal
        ? { index: this.intervalChIndex, elapsedMs: this.kindElapsed.get("intervals") ?? 0, questions: this.intervalLog }
        : null,
      scores,
    };
    return encodeEarRuns(runs);
  }

  private exportProgRun(): ProgRun | null {
    if (!this.challengeActive || this.challengeIndex >= this.challengeTotal) return null;
    return {
      index: this.challengeIndex, elapsedMs: this.challengeElapsedMs, answers: this.challengeAnswers,
      bars: this.challengeBarsCorrect, missed: this.challengeMistakesRecorded,
      questions: this.challengeLog.map((q, i) => (i === this.challengeIndex
        // The open question's guesses reach the log only on Next / Prev.
        ? { ...q, guessDeg: this.challengeGuessDegree, guessExt: this.challengeGuessExt, guessLabel: this.challengeGuessLabel, guessDom: this.challengeGuessDominant }
        : q)),
    };
  }

  /** Restore exportRuns() output: each challenge continues where it was, silently (Play
   *  sounds the question). A kind with no saved run is closed — what "" (reset) does. */
  importRuns(raw: string) {
    const r = decodeEarRuns(raw);
    this.restoreProgRun(r.progression);
    this.restoreIntervalRun(r.interval);
    this.restoreScoreRun("note2chord", r.scores, (on, i, s) => {
      this.n2cChActive = on; this.n2cChIndex = i; this.n2cChScore = s; this.n2cChGuess = null;
      if (on) this.nextN2cChallenge();
    });
    this.restoreScoreRun("flavor", r.scores, (on, i, s) => {
      this.flavorChActive = on; this.flavorChIndex = i; this.flavorChScore = s; this.flavorChAnswered = false;
      if (on) this.drawFlavorQuestion();
    });
    this.restoreScoreRun("inversions", r.scores, (on, i, s) => {
      this.invChActive = on; this.invChIndex = i; this.invChScore = s; this.invChAnswered = false;
      if (on) this.drawInversionQuestion();
    });
    this.restoreScoreRun("augdim", r.scores, (on, i, s) => {
      this.adChActive = on; this.adChIndex = i; this.adChScore = s; this.adChAnswered = false;
      if (on) this.drawAugDimQuestion();
    });
    // Shares prog* with the progression challenge: draw only when it is the one on screen.
    this.restoreScoreRun("advanced", r.scores, (on, i, s) => {
      this.advChActive = on; this.advChIndex = i; this.advChScore = s; this.advChMarked = false;
      if (on && this.specialProgMode) this.nextAdvancedProgression();
    });
    // Land in the restored challenge (switchTab puts these tabs on Practice).
    const t = this.progSubMode;
    if ((t === EarSubMode.Note2Chord && this.n2cChActive) || (t === EarSubMode.Flavor && this.flavorChActive) ||
        (t === EarSubMode.Inversions && this.invChActive) || (t === EarSubMode.AugDim && this.adChActive)) this.earMode = EarMode.Challenge;
    this.notify();
  }

  /** `apply` gets (running, question index, score). A run closed after answering its last
   *  question goes to the score screen and is recorded, as Next would have done. */
  private restoreScoreRun(kind: string, runs: ReadonlyMap<string, ScoreRun>, apply: (on: boolean, index: number, score: number) => void) {
    const run = runs.get(kind);
    if (!run) { apply(false, 0, 0); return; }
    this.markChallengeStart(kind, run.elapsedMs);
    const at = scoreRunResumeIndex(run);
    apply(true, at, run.score);
    if (at >= EAR_RUN_TOTAL && kind !== "advanced") setTimeout(() => this.reportChallengeDone(kind, run.score, EAR_RUN_TOTAL), 0);
  }

  private restoreProgRun(run: ProgRun | null) {
    if (!run) { if (this.challengeActive) this.exitChallenge(); return; }
    this.challengeAnswers = [...run.answers];
    this.challengeBarsCorrect = [...run.bars];
    this.challengeMistakesRecorded = new Set(run.missed);
    this.challengeLog = run.questions.map((q) => ({
      key: q.key as PitchClass, mode: q.prog.mode, prog: q.prog, resolved: [...q.resolved],
      guessDeg: [...q.guessDeg], guessExt: [...q.guessExt], guessLabel: [...q.guessLabel], guessDom: [...q.guessDom],
    }));
    this.challengeElapsedMs = run.elapsedMs;
    this.challengeStartMs = Date.now() - run.elapsedMs;
    this.challengeDurationMs = 0;
    this.challengeIndex = run.index;
    this.challengeActive = true;
    this.applyChallengeQuestion(this.challengeLog[run.index]);
  }

  private restoreIntervalRun(run: IntervalRun | null) {
    if (!run) { this.intervalChActive = false; this.intervalChIndex = 0; this.intervalChAnswered = false; return; }
    this.markChallengeStart("intervals", run.elapsedMs);
    this.intervalLog = [...run.questions];
    this.intervalChIndex = run.index;
    this.intervalChActive = true;
    this.applyIntervalQuestion(this.intervalLog[run.index]);
    this.lastIntervalSemitones = this.intervalLog[this.intervalLog.length - 1].semitones;
    this.intervalChScore = quizIntervalScore(this.intervalLog);
  }

  /** Stop every looping sound this screen owns (practice loop / car mode, drill, library
   *  preview, interval preview), for AppState.stopAllTransports (D3). Unlike release()
   *  it leaves one-shot challenge playback state alone. Kotlin twin: stopTransports(). */
  stopTransports() {
    if (this.carRunning) this.stopCarExercise();
    else if (this.isLooping) this.stopLoop();
    if (this.drillKey !== null) this.stopDrill();
    if (this.libPlayingId !== null) this.libraryStop();
    if (this.intervalPreviewId !== null) this.stopIntervalPreview();
  }

  /** A car exercise is sounding, or waiting its gap before auto-chaining the next one. */
  private get carRunning(): boolean {
    return this.carPhase === CarPhase.Beeps || this.carPhase === CarPhase.Playing
      || (this.carPhase === CarPhase.Between && this.carAutoAdvance);
  }

  /** True while any of the sounds stopTransports() stops is running. */
  get isTransportPlaying(): boolean {
    return this.isLooping || this.carRunning || this.drillKey !== null
      || this.libPlayingId !== null || this.intervalPreviewId !== null;
  }

  /** Leaving the screen: stop every sound it owns — loops, library preview, drill,
   *  interval preview — then cancel the one-shot runs (D4; Kotlin release() runs the
   *  same list). */
  release() {
    this.stopLoop();
    this.libraryStop();
    this.stopDrill();
    if (this.intervalPreviewId !== null) this.stopIntervalPreview();
    this.cadenceToken++; this.flavorToken++; this.n2cToken++; this.invToken++; this.adToken++;
    this.intervalToken++;
    // The bumped tokens stop the runs' finally blocks from clearing these.
    this.flavorPlaying = false;
    this.intervalPlaying = false;
    this.n2cPlaying = false;
  }
}
