// The pure question logic of the ear-training quizzes, lifted out of EarTrainingState so
// it is checkable without a DOM or an audio engine (backend review G1): question drawing,
// grading, miss recording (incl. the "save the exact rendition on a miss" rule) and the
// small helpers the challenges share. The state class keeps the observable fields and the
// audio jobs, and calls these.
//
// Draws take the caller's Rng and consume it in exactly the order the state did.
//
// Mirror of Kotlin theory/.../EarQuiz.kt (object EarQuiz). Names carry a `quiz` prefix
// because the theory barrel re-exports everything flat.

import { PitchClass } from "./core";
import { parseChord, QUALITIES } from "./chords";
import { Rng } from "./random";
import {
  TrainingMode, ChordTypeLevel, DegreeInfo, Progression, ResolvedChord, EarTrainingDegrees, MINOR_DOMINANT,
  romanSuffix, romanLabel, joinRoman, majorRelativeDegree, degreeFromMajorRelative, romanLabelForQuality,
  progressionFromKey, progressionKey, MissedTake, MissedBar, decodeMissedTake,
  IntervalSource, IntervalDirection, IntervalMissStat, INTERVAL_CHOICES, INTERVAL_BOX_STEPS,
  intervalStepSemitones, drawAvoiding, weightedIntervalMissPick,
} from "./eartraining";
import { inversionCount, inversionMidis, inversionGuessCorrect } from "./inversions";
import { n2cLabel, N2C_MAJOR_TEST_OFFSETS, N2C_MINOR_TEST_OFFSETS } from "./note2chord";

/** Previous/Next history depth of the Note2Chord / Inversions / Aug-Dim trainers. */
export const QUIZ_HISTORY_CAP = 32;
/** The base MIDI note of the block-tone fallback (a bar with no guitar voicing). */
export const QUIZ_BLOCK_BASE_MIDI = 52;

/** Kotlin String.compareTo order (UTF-16 code units), what `.sorted()` uses there. */
const byCodeUnit = (a: string, b: string): number => (a < b ? -1 : a > b ? 1 : 0);

// ---------------------------------------------------------------------------------
// Progression challenge: answer options + grading
// ---------------------------------------------------------------------------------

/** The challenge asks for an extension (mix mode always does: bars vary in level). */
export function quizNeedsExt(mixAll: boolean, level: ChordTypeLevel): boolean {
  return mixAll || level !== ChordTypeLevel.Triads;
}

/** Fixed 7ths (not mix): one key per degree carries the whole answer ("V7"). */
export function quizCombinedMode(mixAll: boolean, level: ChordTypeLevel): boolean {
  return !mixAll && level === ChordTypeLevel.Sevenths;
}

/** Bar `i` sounds the harmonic-minor dominant (a major V / V7 in a minor key). */
export function quizBarIsDominant(prog: Progression | null, mode: TrainingMode, i: number): boolean {
  return mode === TrainingMode.Minor && (prog?.dominantBars ?? []).includes(i);
}

/** The harmonic-minor dominant can be a bar, so its suffixes join the options. */
export function quizDominantInPlay(mode: TrainingMode, harmonicMinor: boolean, prog: Progression | null): boolean {
  return mode === TrainingMode.Minor && (harmonicMinor || (prog?.dominantBars ?? []).length > 0);
}

/** The extension suffix `info`'s degree takes with `quality` ("7", "maj9", "ø7"…). */
export function quizExtSuffix(info: DegreeInfo, quality: string): string {
  return romanSuffix(info.roman, romanLabel(info.roman, quality)) ?? "";
}

function extDegreeInfos(mode: TrainingMode, dominantInPlay: boolean): DegreeInfo[] {
  const infos = [...EarTrainingDegrees(mode).values()];
  if (dominantInPlay) infos.push(MINOR_DOMINANT);
  return infos;
}

/** Distinct extension-label options for `mode` + `level`. Mix spans triad ("") + 7th +
 *  extended suffixes so every possible bar is answerable. Empty when none is asked. */
export function quizExtOptions(mode: TrainingMode, level: ChordTypeLevel, mixAll: boolean, dominantInPlay: boolean): string[] {
  if (!quizNeedsExt(mixAll, level)) return [];
  const infos = extDegreeInfos(mode, dominantInPlay);
  if (mixAll) {
    const labels = new Set<string>([""]);   // "" = triad / no extension
    for (const info of infos) {
      labels.add(quizExtSuffix(info, info.seventhQuality));
      if (info.extendedOptions.length) info.extendedOptions.forEach(([, suffix]) => labels.add(suffix));
      else labels.add(quizExtSuffix(info, info.extendedQuality));
    }
    return [...labels].sort(byCodeUnit);
  }
  const out: string[] = [];
  for (const info of infos) {
    if (level === ChordTypeLevel.Sevenths) out.push(quizExtSuffix(info, info.seventhQuality));
    else if (level === ChordTypeLevel.Extended) {
      if (info.extendedOptions.length) info.extendedOptions.forEach(([, suffix]) => out.push(suffix));
      else out.push(quizExtSuffix(info, info.extendedQuality));
    }
  }
  return [...new Set(out.filter((x) => x.length))].sort(byCodeUnit);
}

/** Extension suffixes offered after picking keyboard key `majorRel` in Extended mode:
 *  only what is diatonic on THAT chord. Mix keeps the full union. */
export function quizExtOptionsForDegree(
  majorRel: number, mode: TrainingMode, level: ChordTypeLevel, mixAll: boolean, dominantInPlay: boolean,
): string[] {
  if (mixAll || level !== ChordTypeLevel.Extended) return quizExtOptions(mode, level, mixAll, dominantInPlay);
  const deg = degreeFromMajorRelative(majorRel, mode);
  const info = EarTrainingDegrees(mode).get(deg);
  if (!info) return [];
  const own = info.extendedOptions.length
    ? [...new Set(info.extendedOptions.map(([, suffix]) => suffix))]
    : [quizExtSuffix(info, info.extendedQuality)];
  // Degree 5 in minor may be the harmonic dominant (V7b9): offer its suffix too.
  if (deg !== 5 || !dominantInPlay) return own;
  return [...new Set([...own, quizExtSuffix(MINOR_DOMINANT, MINOR_DOMINANT.extendedQuality)])];
}

/** Correct extension label of bar `i` (suffix of its Roman label), or "" if none. A
 *  harmonic-minor dominant bar strips the "V" prefix ("" / "7" / "7b9"). */
export function quizCorrectExtLabel(
  prog: Progression | null, mode: TrainingMode, resolved: readonly ResolvedChord[], i: number,
): string {
  const deg = prog?.degrees[i];
  if (deg == null) return "";
  const info = quizBarIsDominant(prog, mode, i) ? MINOR_DOMINANT : EarTrainingDegrees(mode).get(deg);
  if (!info) return "";
  const label = resolved[i]?.romanLabel;
  return label === undefined ? "" : romanSuffix(info.roman, label) ?? "";
}

/** Grades the bars of ONE challenge question against the user's per-bar guesses (degree
 *  1..7 in the key's own mode, extension suffix, harmonic-dominant flag). */
export class QuizBarGrader {
  constructor(
    readonly prog: Progression | null,
    readonly mode: TrainingMode,
    readonly resolved: readonly ResolvedChord[],
    readonly needsExt: boolean,
    readonly guessDegree: readonly (number | null)[],
    readonly guessExt: readonly (string | null)[],
    readonly guessDominant: readonly boolean[],
  ) {}

  correctExtLabel(i: number): string { return quizCorrectExtLabel(this.prog, this.mode, this.resolved, i); }

  /** null = bar not fully answered yet; true/false = correct/incorrect. The degree must
   *  match AND the major-V / natural-v choice must match the bar. */
  barCorrect(i: number): boolean | null {
    const deg = this.prog?.degrees[i];
    if (deg == null) return null;
    const g = this.guessDegree[i];
    if (g == null) return null;
    if (this.needsExt && this.guessExt[i] == null) return null;
    const degOk = g === deg && (this.guessDominant[i] === true) === quizBarIsDominant(this.prog, this.mode, i);
    const extOk = !this.needsExt || this.guessExt[i] === this.correctExtLabel(i);
    return degOk && extOk;
  }

  /** Every bar carries a verdict (false with no progression). */
  allAnswered(): boolean {
    const n = this.prog?.degrees.length;
    if (!n) return false;
    for (let i = 0; i < n; i++) if (this.barCorrect(i) === null) return false;
    return true;
  }

  /** Bars counted right when the question is finalized on Next / Prev: "skip = credit" —
   *  right if answered correctly OR left with no degree at all. Null with no progression. */
  skipCreditCount(): number | null {
    const degrees = this.prog?.degrees;
    if (!degrees) return null;
    let n = 0;
    degrees.forEach((_, i) => { if (this.barCorrect(i) === true || this.guessDegree[i] == null) n++; });
    return n;
  }

  /** Once every bar is answered: the number right (the auto-mark). Null while any bar is
   *  still open, or with no progression. */
  autoMarkCount(): number | null {
    const degrees = this.prog?.degrees;
    if (!degrees) return null;
    for (let i = 0; i < degrees.length; i++) if (this.barCorrect(i) === null) return null;
    let n = 0;
    degrees.forEach((_, i) => { if (this.barCorrect(i) === true) n++; });
    return n;
  }
}

/** Progressions right out of the round: every bar right AND not sent to the Drill list. */
export function quizScore(answers: readonly (boolean | null)[], missed: ReadonlySet<number>): number {
  return answers.filter((a, i) => a === true && !missed.has(i)).length;
}

/** The question at `index` is counted as a miss on Next: diatonic, in range, not yet
 *  recorded, and finalized wrong. */
export function quizShouldRecordMiss(
  special: boolean, index: number, total: number, recorded: ReadonlySet<number>, answers: readonly (boolean | null)[],
): boolean {
  return !special && index >= 0 && index < total && !recorded.has(index) && answers[index] === false;
}

/** "Mark wrong" may put the current question on the Drill list. */
export function quizCanMarkWrong(
  special: boolean, active: boolean, index: number, total: number, recorded: ReadonlySet<number>,
): boolean {
  return !special && active && index >= 0 && index < total && !recorded.has(index);
}

// ---------------------------------------------------------------------------------
// Degree keyboard
// ---------------------------------------------------------------------------------

/** The 7 keys of the shown Roman row, each paired with the relative-major degree it
 *  answers as. In fixed-7ths mode the key shows the 7th (the key IS the answer). */
export function quizKeyboardKeys(minor: boolean, combined: boolean): [number, string][] {
  const mode = minor ? TrainingMode.Minor : TrainingMode.Major;
  const map = EarTrainingDegrees(mode);
  const out: [number, string][] = [];
  for (let pos = 1; pos <= 7; pos++) {
    const info = map.get(pos);
    const roman = info?.roman ?? String(pos);
    const label = combined && info ? romanLabel(info.roman, info.seventhQuality) : roman;
    out.push([majorRelativeDegree(pos, mode), label]);
  }
  return out;
}

/** A committed keyboard answer: the degree in the key's own mode, the extension to store
 *  (`ext` null = leave the bar's extension as it was) and the square's label. */
export interface QuizKeyboardAnswer { degree: number; ext: string | null; label: string }

export function quizKeyboardAnswer(
  majorRel: number, roman: string, ext: string | null, dominant: boolean,
  mode: TrainingMode, combined: boolean, needsExt: boolean,
): QuizKeyboardAnswer {
  const deg = degreeFromMajorRelative(majorRel, mode);
  const info = dominant ? MINOR_DOMINANT : EarTrainingDegrees(mode).get(deg);
  // roman already carries the 7th in combined mode (quizKeyboardKeys).
  if (combined) return { degree: deg, ext: info ? quizExtSuffix(info, info.seventhQuality) : "", label: roman };
  if (needsExt) return { degree: deg, ext: ext ?? "", label: joinRoman(roman, ext ?? "") };
  return { degree: deg, ext: null, label: roman };
}

// ---------------------------------------------------------------------------------
// Question drawing
// ---------------------------------------------------------------------------------

/** The modes a fresh question may be in (Major when both are off). */
export function quizQuestionModes(includeMajor: boolean, includeMinor: boolean): TrainingMode[] {
  const out: TrainingMode[] = [];
  if (includeMajor) out.push(TrainingMode.Major);
  if (includeMinor) out.push(TrainingMode.Minor);
  if (out.length === 0) out.push(TrainingMode.Major);
  return out;
}

/** A fresh question's mode: the I→iii drill is major-only (no draw), else a random
 *  allowed mode. */
export function quizFreshQuestionMode(includeMajor: boolean, includeMinor: boolean, iiiFocus: boolean, rng: Rng): TrainingMode {
  const candidates = quizQuestionModes(includeMajor, includeMinor);
  return iiiFocus ? TrainingMode.Major : candidates[rng.int(candidates.length)];
}

/** The question key: the fixed key, else a random one. */
export function quizQuestionKey(fixedKey: PitchClass | null, rng: Rng): PitchClass {
  return fixedKey ?? (rng.int(12) as PitchClass);
}

/** Weighted draw from the tracked Drill list (`pool` = progression key → miss count, in
 *  the store's order): missed 3× is three times as likely as once. Avoids `lastKey` when
 *  the pool allows. Null when nothing usable is tracked. */
export function quizPickDrillProgression(
  pool: ReadonlyArray<readonly [string, number]>, lastKey: string | null, rng: Rng,
): [string, Progression] | null {
  const usablePool: { k: string; count: number; prog: Progression }[] = [];
  for (const [k, count] of pool) {
    const prog = progressionFromKey(k);
    if (prog !== null && count > 0) usablePool.push({ k, count, prog });
  }
  if (usablePool.length === 0) return null;
  const usable = usablePool.length >= 2 ? usablePool.filter((e) => e.k !== lastKey) : usablePool;
  const total = usable.reduce((a, e) => a + e.count, 0);
  let r = rng.int(total);
  let picked = usable[usable.length - 1];
  for (const e of usable) { if (r < e.count) { picked = e; break; } r -= e.count; }
  return [picked.k, picked.prog];
}

// ---------------------------------------------------------------------------------
// Fresh questions: never one already asked, never chords just heard
// ---------------------------------------------------------------------------------

/** Draws tried before settling for the least revealing one. */
export const QUIZ_FRESH_DRAW_TRIES = 200;

/** A chord as the ear remembers it: root pitch class × 2, + 1 when its third is minor
 *  (Am, Am7 and Am9 are one chord to the ear; A and A7 another). Null if unparsable. */
export function quizHeardChordId(symbol: string): number | null {
  const parsed = parseChord(symbol);
  if (!parsed) return null;
  const semis = parsed[1].intervals.map((iv) => iv % 12);
  return parsed[0] * 2 + (semis.includes(3) && !semis.includes(4) ? 1 : 0);
}

/** How much a candidate question gives away: 100 when its progression was already
 *  asked (`usedKeys`), plus 1 per chord it shares with the question just heard. */
export function quizFreshQuestionCost(
  prog: Progression, resolved: readonly ResolvedChord[], usedKeys: ReadonlySet<string>, previous: readonly ResolvedChord[],
): number {
  const ids = (rs: readonly ResolvedChord[]): Set<number> =>
    new Set(rs.map((r) => quizHeardChordId(r.symbol)).filter((v): v is number => v !== null));
  const prev = ids(previous);
  const shared = [...ids(resolved)].filter((id) => prev.has(id)).length;
  return (usedKeys.has(progressionKey(prog)) ? 100 : 0) + shared;
}

/** `draw` until a candidate costs 0, at most QUIZ_FRESH_DRAW_TRIES times; else the
 *  cheapest one (the first on ties). With a fixed key the tonic is usually shared. */
export function quizDrawFresh<T>(draw: () => T, cost: (t: T) => number): T {
  let best = draw();
  let bestCost = cost(best);
  for (let tries = 1; bestCost > 0 && tries < QUIZ_FRESH_DRAW_TRIES; tries++) {
    const c = draw();
    const k = cost(c);
    if (k < bestCost) { best = c; bestCost = k; }
  }
  return best;
}

// ---------------------------------------------------------------------------------
// Misses: the take actually heard, and the drill that replays it
// ---------------------------------------------------------------------------------

/** Close-position block tones of `symbol` from `base` + root; null if unparseable. */
export function quizBlockMidis(symbol: string, base: number = QUIZ_BLOCK_BASE_MIDI): number[] | null {
  const parsed = parseChord(symbol);
  if (!parsed) return null;
  const rootMidi = base + parsed[0];
  return parsed[1].intervals.map((iv) => rootMidi + iv);
}

/** The rendition of a missed question exactly as it sounded: its key and, per bar, the
 *  resolved symbol + the pitches the loop played (`voiced` = the voice-led shape's
 *  pitches, null where the bar had no shape and fell back to block tones). Null when a bar
 *  can't be voiced at all — the "save exact rendition on miss" rule. */
export function quizMissedTake(keyPc: number, symbols: readonly string[], voiced: readonly (number[] | null)[]): MissedTake | null {
  const bars: MissedBar[] = [];
  for (let i = 0; i < symbols.length; i++) {
    const midis = voiced[i] ?? quizBlockMidis(symbols[i]);
    if (midis === null) return null;
    bars.push({ symbol: symbols[i], midis });
  }
  return { keyPc: keyPc as PitchClass, bars };
}

/** The stored take for a drill, when it decodes and matches the progression's bars. */
export function quizDrillTake(raw: string | null, prog: Progression): MissedTake | null {
  const decoded = raw ? decodeMissedTake(raw) : null;
  return decoded && decoded.bars.length === prog.degrees.length ? decoded : null;
}

/** The drill's key: the take's (as heard), else the canonical C major / A minor. */
export function quizDrillTonic(prog: Progression, take: MissedTake | null): PitchClass {
  return (take ? take.keyPc : (prog.mode === TrainingMode.Major ? 0 : 9)) as PitchClass;
}

/** `fresh` with each bar's SYMBOL replaced by the take's and its Roman re-derived from
 *  that symbol — an extension the quiz rolled is drilled as heard. */
export function quizDrillResolve(fresh: readonly ResolvedChord[], prog: Progression, take: MissedTake | null): ResolvedChord[] {
  if (take === null) return [...fresh];
  return fresh.map((rc, i) => {
    const sym = take.bars[i].symbol;
    const parsed = parseChord(sym);
    return parsed
      ? { ...rc, symbol: sym, root: parsed[0], romanLabel: romanLabelForQuality(prog, i, parsed[1].symbol) ?? rc.romanLabel }
      : rc;
  });
}

/** The pitches each drill bar plays: a forced inversion is a close voicing from 48 + root;
 *  "auto" is the take's pitches AS HEARD when there are any, else `earMidis` of the
 *  voice-led `shapes` entry, else block tones. */
export function quizDrillBarMidis<S>(
  resolved: readonly ResolvedChord[], inversions: readonly (number | null)[], shapes: readonly (S | null)[],
  take: MissedTake | null, earMidis: (s: S) => number[],
): number[][] {
  return resolved.map((rc, i) => {
    const parsed = parseChord(rc.symbol);
    if (!parsed) return [];
    const [root, q] = parsed;
    const inv = inversions[i];
    if (inv != null) return inversionMidis(48 + root, q, inv);
    const shape = shapes[i] ?? null;
    if (shape === null) return q.intervals.map((iv) => QUIZ_BLOCK_BASE_MIDI + root + iv);
    const heard = take?.bars[i]?.midis;
    return heard && heard.length > 0 ? heard : earMidis(shape);
  });
}

/** Inversions of `symbol`'s chord (root..n-1); 0 if unparseable. */
export function quizInversionCountOf(symbol: string): number {
  const parsed = parseChord(symbol);
  return parsed ? inversionCount(parsed[1]) : 0;
}

/** A drill bar's override cycle: auto → root → 1st → … → last → auto. */
export function quizNextDrillInversion(cur: number | null, count: number): number | null {
  return cur === null ? 0 : (cur + 1 >= count ? null : cur + 1);
}

/** "All bars to inversion `inv`", clamped to what a bar with `count` inversions has. */
export function quizClampDrillInversion(inv: number | null, count: number): number | null {
  return inv === null ? null : Math.min(inv, Math.max(count - 1, 0));
}

// ---------------------------------------------------------------------------------
// Interval challenge
// ---------------------------------------------------------------------------------

/** One asked interval question as it stands — kept so ‹ Prev can revisit it. */
export interface QuizIntervalQuestion {
  key: PitchClass; questionMode: TrainingMode; semitones: number; ascending: boolean;
  step: number | null; guess: number | null; answered: boolean; missRecorded: boolean;
}

/** One interval draw: direction, heard size, and the scale step (null = chromatic). */
export interface QuizIntervalDraw { ascending: boolean; semitones: number; step: number | null }

/** Score of an interval round: answered questions whose guess is the asked size. */
export function quizIntervalScore(log: readonly QuizIntervalQuestion[]): number {
  return log.filter((x) => x.answered && x.guess === x.semitones).length;
}

/** `q` was answered wrong and its miss is not saved yet. */
export function quizIntervalMissToRecord(q: QuizIntervalQuestion | null | undefined): boolean {
  return !!q && q.answered && q.guess !== null && q.guess !== q.semitones && !q.missRecorded;
}

/** Tonic MIDI of key `keyPc`, anchored near C4 (F#3..F4) so both directions stay audible. */
export function quizIntervalTonicMidi(keyPc: number): number {
  return 60 + (((keyPc + 6) % 12) - 6);
}

/** The selected steps that apply to the shown boxes (the defaults when none do). */
export function quizIntervalActiveSteps(steps: ReadonlySet<number>, scaleSteps: ReadonlySet<number>): Set<number> {
  const on = INTERVAL_BOX_STEPS.filter((s) => steps.has(s));
  return new Set(on.length > 0 ? on : scaleSteps);
}

/** Draw the next interval question (never the same size as `previous` when avoidable):
 *  from the saved misses (weighted, in the direction each was missed) when that list is
 *  non-empty, else from the active scale steps (diatonic) or all sizes (chromatic). */
export function quizDrawInterval(
  source: IntervalSource, direction: IntervalDirection, activeSteps: ReadonlySet<number>, includeUnison: boolean,
  missStats: readonly IntervalMissStat[], previous: number | null, rng: Rng,
): QuizIntervalDraw {
  return drawAvoiding(previous, (x: QuizIntervalDraw) => x.semitones, (): QuizIntervalDraw => {
    const m = weightedIntervalMissPick([...missStats], rng.int(1_000_000) / 1_000_000);
    if (m) {
      // Diatonic keeps the key's scale step (intervalStepSemitones is its own inverse).
      const step = source === IntervalSource.Diatonic ? intervalStepSemitones(m.asked, m.ascending) : null;
      return { ascending: m.ascending, semitones: m.asked, step };
    }
    const up = direction === IntervalDirection.Ascending ? true
      : direction === IntervalDirection.Descending ? false
      : rng.int(2) === 0;
    if (source === IntervalSource.Diatonic) {
      const pool = [...activeSteps].sort((x, y) => x - y);
      const step = pool[rng.int(pool.length)];
      return { ascending: up, semitones: intervalStepSemitones(step, up), step };
    }
    const lo = includeUnison ? 0 : 1;
    return { ascending: up, semitones: lo + rng.int(INTERVAL_CHOICES.length - lo), step: null };   // lo..12
  });
}

// ---------------------------------------------------------------------------------
// Chord flavor, inversions, aug/dim, Note2Chord
// ---------------------------------------------------------------------------------

/** Diatonic (degree, quality) pairs of `mode` — triad, 7th and extended per degree —
 *  keeping only `allowed` qualities when given. */
export function quizFlavorCandidates(mode: TrainingMode, allowed: ReadonlySet<string> | null): [number, string][] {
  const out: [number, string][] = [];
  for (const [deg, info] of EarTrainingDegrees(mode)) {
    const quals = new Set<string>([info.triadQuality, info.seventhQuality]);
    if (info.extendedOptions.length) info.extendedOptions.forEach(([qual]) => quals.add(qual));
    else quals.add(info.extendedQuality);
    for (const q of quals) if (allowed === null || allowed.has(q)) out.push([deg, q]);
  }
  return out;
}

/** Guess/audition flavors: diatonic in `mode`, enabled, for `forDegree` when given, in
 *  `palette` order; the whole enabled palette when that is empty. */
export function quizFlavorQualityOptions(
  palette: readonly string[], mode: TrainingMode, allowed: ReadonlySet<string>, forDegree: number | null,
): string[] {
  const candidates = quizFlavorCandidates(mode, allowed);
  const diatonic = new Set((forDegree != null ? candidates.filter(([d]) => d === forDegree) : candidates).map(([, q]) => q));
  const ordered = palette.filter((q) => diatonic.has(q));
  return ordered.length ? ordered : palette.filter((q) => allowed.has(q));
}

export interface QuizFlavorDraw { key: PitchClass; mode: TrainingMode; degree: number; quality: string }

/** A flavor question: key, then mode, then a diatonic chord the user enabled (all
 *  diatonic chords when the palette excludes every one). */
export function quizDrawFlavor(
  fixedKey: PitchClass | null, includeMajor: boolean, includeMinor: boolean, allowed: ReadonlySet<string>, rng: Rng,
): QuizFlavorDraw {
  const key = quizQuestionKey(fixedKey, rng);
  const modes = quizQuestionModes(includeMajor, includeMinor);
  const mode = modes[rng.int(modes.length)];
  let candidates = quizFlavorCandidates(mode, allowed);
  if (candidates.length === 0) candidates = quizFlavorCandidates(mode, null);
  const [degree, quality] = candidates[rng.int(candidates.length)];
  return { key, mode, degree, quality };
}

export function quizFlavorGuessCorrect(guessDegree: number | null, guessQuality: string | null, degree: number, quality: string): boolean {
  return guessDegree === degree && guessQuality === quality;
}

/** Inversions of quality `symbol` (3 for an unknown one, like the trainer's default). */
export function quizInvCount(symbol: string): number {
  const q = QUALITIES.get(symbol);
  return q ? inversionCount(q) : 3;
}

export interface QuizInversionDraw { root: PitchClass; quality: string; inversion: number }

/** An inversions question: quality from `allowed` (root triad when empty), root, inversion. */
export function quizDrawInversion(allowed: ReadonlySet<string>, rng: Rng): QuizInversionDraw {
  const pool = allowed.size ? [...allowed] : [""];
  const quality = pool[rng.int(pool.length)];
  const root = rng.int(12) as PitchClass;
  return { root, quality, inversion: rng.int(quizInvCount(quality)) };
}

/** Right: exact, or any inversion of a symmetric chord. False with no guess. */
export function quizInversionGuessCorrect(guess: number | null, quality: string, inversion: number): boolean {
  if (guess === null) return false;
  const q = QUALITIES.get(quality);
  return q ? inversionGuessCorrect(q, guess, inversion) : guess === inversion;
}

/** An aug/dim question: quality from `allowed` (aug + dim when empty), then root. */
export function quizDrawAugDim(allowed: ReadonlySet<string>, rng: Rng): [PitchClass, string] {
  const pool = allowed.size ? [...allowed] : ["aug", "dim"];
  const quality = pool[rng.int(pool.length)];
  return [rng.int(12) as PitchClass, quality];
}

/** "Augmented" / "Diminished" family of an aug/dim-trainer quality. */
export function quizAugDimFamily(sym: string): string {
  return sym.startsWith("aug") || sym === "7#5" || sym === "maj7#5" ? "Augmented" : "Diminished";
}

/** Close tones of quality `symbol` on `rootPc` from the block base; empty if unknown. */
export function quizQualityMidis(rootPc: number, symbol: string): number[] {
  const q = QUALITIES.get(symbol);
  return q ? q.intervals.map((iv) => QUIZ_BLOCK_BASE_MIDI + rootPc + iv) : [];
}

/** Note2Chord answer labels across major + minor diatonic test notes. */
export function quizN2cAnswerOptions(): string[] {
  return [...new Set([...N2C_MAJOR_TEST_OFFSETS, ...N2C_MINOR_TEST_OFFSETS])].sort((a, b) => a - b).map(n2cLabel);
}

/** The pitch of `testPc` that sits just above the chord (highest note + 4, searched
 *  outward, up first). */
export function quizNearestMidiAboveChord(testPc: number, chordMidis: readonly number[]): number {
  const target = (chordMidis.length ? Math.max(...chordMidis) : 60) + 4;
  for (let delta = 0; delta <= 12; delta++) {
    for (const sign of [1, -1]) {
      const c = target + sign * delta;
      if (c >= 0 && c <= 127 && ((c % 12) + 12) % 12 === testPc) return c;
    }
  }
  return 60 + testPc;
}

/** Append `item` to a Previous/Next `history` whose cursor is `index`: forward entries past
 *  the cursor are dropped, the oldest falls off past QUIZ_HISTORY_CAP. Returns the new
 *  cursor (the last entry). */
export function quizPushHistory<T>(history: T[], index: number, item: T): number {
  while (history.length - 1 > index && history.length > 0) history.pop();
  history.push(item);
  if (history.length > QUIZ_HISTORY_CAP) history.shift();
  return history.length - 1;
}
