// The saved form of the ear-training challenges in progress, so closing the app does not put
// a half-done challenge back to question 1 with a score of 0. "key=value" lines (Kv); a run
// that does not decode completely is dropped, never half-restored.
//
// Mirror: theory/.../EarRuns.kt (same text, byte for byte).

import { PitchClass } from "./core";
import { parseChord } from "./chords";
import { Progression, ResolvedChord, TrainingMode, progressionFromKey, progressionKey } from "./eartraining";
import { QuizIntervalQuestion } from "./earQuiz";
import { Kv } from "./sessionCodecs";

/** One question of a running progression challenge, with the user's guesses per bar. */
export interface ProgRunQuestion {
  key: number;
  prog: Progression;
  /** The chords as heard (a "mix" question randomizes their types, so they are saved). */
  resolved: readonly ResolvedChord[];
  guessDeg: readonly (number | null)[];
  guessExt: readonly (string | null)[];
  guessLabel: readonly (string | null)[];
  guessDom: readonly boolean[];
}

/** A progression challenge in progress. `missed` = questions already on the Drill list. */
export interface ProgRun {
  index: number;
  elapsedMs: number;
  answers: readonly (boolean | null)[];
  bars: readonly number[];
  missed: ReadonlySet<number>;
  questions: readonly ProgRunQuestion[];
}

/** An interval challenge in progress. Its score is derived from `questions`. */
export interface IntervalRun { index: number; elapsedMs: number; questions: readonly QuizIntervalQuestion[] }

/** Any other challenge in progress. Its open question is not saved: restoring draws a new
 *  one, at scoreRunResumeIndex. */
export interface ScoreRun { index: number; score: number; answered: boolean; elapsedMs: number }

/** Every challenge in progress: null / absent = none of that kind is running. */
export interface EarRuns {
  progression: ProgRun | null;
  interval: IntervalRun | null;
  /** Keyed by EAR_RUN_SCORE_KINDS. */
  scores: ReadonlyMap<string, ScoreRun>;
}

/** Questions per challenge, all kinds. */
export const EAR_RUN_TOTAL = 10;
export const EAR_RUN_SCORE_KINDS: readonly string[] = ["note2chord", "flavor", "advanced", "inversions", "augdim"];

/** The question to continue on; EAR_RUN_TOTAL = the last one was answered. */
export const scoreRunResumeIndex = (r: ScoreRun): number => (r.answered ? r.index + 1 : r.index);

const BARS = 4;
const NONE = "-";
const optS = (v: string | null): string => (v === null ? NONE : "+" + v);
const optI = (v: number | null): string => (v === null ? NONE : String(v));

export function encodeEarRuns(r: EarRuns): string {
  const m: Record<string, string> = {};
  const p = r.progression;
  if (p) {
    m.prog = [
      p.index, p.elapsedMs, p.answers.map((a) => (a === null ? NONE : Kv.b(a))).join(""),
      p.bars.join(""), [...p.missed].sort((a, b) => a - b).join(","),
    ].join("\t");
    p.questions.forEach((q, i) => { m[`prog${i}`] = encodeProgQuestion(q); });
  }
  if (r.interval) {
    m.interval = `${r.interval.index}\t${r.interval.elapsedMs}`;
    r.interval.questions.forEach((q, i) => { m[`interval${i}`] = encodeIntervalQuestion(q); });
  }
  for (const k of EAR_RUN_SCORE_KINDS) {
    const s = r.scores.get(k);
    if (s) m[k] = `${s.index}\t${s.score}\t${Kv.b(s.answered)}\t${s.elapsedMs}`;
  }
  return Kv.encode(m);
}

export function decodeEarRuns(raw: string): EarRuns {
  const m = Kv.decode(raw);
  const scores = new Map<string, ScoreRun>();
  for (const k of EAR_RUN_SCORE_KINDS) {
    const s = decodeScore(m.get(k));
    if (s) scores.set(k, s);
  }
  return { progression: decodeProg(m), interval: decodeInterval(m), scores };
}

function encodeProgQuestion(q: ProgRunQuestion): string {
  return [
    q.key, progressionKey(q.prog),
    q.resolved.map((c) => `${c.symbol}^${c.romanLabel}^${c.root}`).join("|"),
    q.guessDeg.map(optI).join("|"), q.guessExt.map(optS).join("|"), q.guessLabel.map(optS).join("|"),
    q.guessDom.map((b) => Kv.b(b)).join(""),
  ].join("\t");
}

function encodeIntervalQuestion(q: QuizIntervalQuestion): string {
  return [
    q.key, q.questionMode, q.semitones, Kv.b(q.ascending), optI(q.step), optI(q.guess), Kv.b(q.answered), Kv.b(q.missRecorded),
  ].join("\t");
}

function intIn(v: string | undefined, lo: number, hi: number): number | null {
  const n = Kv.int(v);
  return n !== null && n >= lo && n <= hi ? n : null;
}
const indexOf = (v: string | undefined): number | null => intIn(v, 0, EAR_RUN_TOTAL - 1);
const elapsedOf = (v: string | undefined): number | null => intIn(v, 0, 2147483647);

/** Exactly `n` items, every one readable (undefined = unreadable); else null. */
function allOf<T>(items: readonly string[], n: number, parse: (s: string) => T | undefined): T[] | null {
  if (items.length !== n) return null;
  const out: T[] = [];
  for (const s of items) { const v = parse(s); if (v === undefined) return null; out.push(v); }
  return out;
}
const optIntOf = (lo: number, hi: number) => (s: string): number | null | undefined =>
  (s === NONE ? null : intIn(s, lo, hi) ?? undefined);
const optStrOf = (s: string): string | null | undefined =>
  (s === NONE ? null : s.startsWith("+") ? s.slice(1) : undefined);
const boolOf = (s: string): boolean | undefined => Kv.bool(s) ?? undefined;

function decodeScore(raw: string | undefined): ScoreRun | null {
  const f = raw?.split("\t");
  if (!f || f.length !== 4) return null;
  const index = indexOf(f[0]);
  const answered = Kv.bool(f[2]);
  const elapsedMs = elapsedOf(f[3]);
  if (index === null || answered === null || elapsedMs === null) return null;
  const score = intIn(f[1], 0, index + (answered ? 1 : 0));
  return score === null ? null : { index, score, answered, elapsedMs };
}

type Lines = ReturnType<typeof Kv.decode>;

/** The "[prefix]0", "[prefix]1"… lines; null when one is unreadable or the current one
 *  (at `index`) is missing. */
function questions<T>(m: Lines, prefix: string, index: number, parse: (raw: string) => T | null): T[] | null {
  const out: T[] = [];
  for (let i = 0; i < EAR_RUN_TOTAL; i++) {
    const raw = m.get(`${prefix}${i}`);
    if (raw === undefined) break;
    const q = parse(raw);
    if (q === null) return null;
    out.push(q);
  }
  return index < out.length ? out : null;
}

function decodeProg(m: Lines): ProgRun | null {
  const f = m.get("prog")?.split("\t");
  if (!f || f.length !== 5) return null;
  const index = indexOf(f[0]);
  const elapsedMs = elapsedOf(f[1]);
  const answers = allOf(f[2].split(""), EAR_RUN_TOTAL, (c) => (c === NONE ? null : boolOf(c)));
  const bars = allOf(f[3].split(""), EAR_RUN_TOTAL, (c) => intIn(c, 0, BARS) ?? undefined);
  const missedText = f[4] === "" ? [] : f[4].split(",");
  const missed = allOf(missedText, missedText.length, (s) => indexOf(s) ?? undefined);
  if (index === null || elapsedMs === null || !answers || !bars || !missed) return null;
  const qs = questions(m, "prog", index, decodeProgQuestion);
  return qs && { index, elapsedMs, answers, bars, missed: new Set(missed), questions: qs };
}

function decodeInterval(m: Lines): IntervalRun | null {
  const f = m.get("interval")?.split("\t");
  if (!f || f.length !== 2) return null;
  const index = indexOf(f[0]);
  const elapsedMs = elapsedOf(f[1]);
  if (index === null || elapsedMs === null) return null;
  const qs = questions(m, "interval", index, decodeIntervalQuestion);
  return qs && { index, elapsedMs, questions: qs };
}

function decodeProgQuestion(raw: string): ProgRunQuestion | null {
  const f = raw.split("\t");
  if (f.length !== 7) return null;
  const key = intIn(f[0], 0, 11);
  const prog = progressionFromKey(f[1]);
  const resolved = allOf<ResolvedChord>(f[2].split("|"), BARS, (c) => {
    const p = c.split("^");
    const root = intIn(p[2], 0, 11);
    return p.length !== 3 || root === null || parseChord(p[0]) === null ? undefined
      : { symbol: p[0], romanLabel: p[1], root: root as PitchClass };
  });
  const guessDeg = allOf(f[3].split("|"), BARS, optIntOf(1, 7));
  const guessExt = allOf(f[4].split("|"), BARS, optStrOf);
  const guessLabel = allOf(f[5].split("|"), BARS, optStrOf);
  const guessDom = allOf(f[6].split(""), BARS, boolOf);
  if (key === null || !prog || !resolved || !guessDeg || !guessExt || !guessLabel || !guessDom) return null;
  return { key, prog, resolved, guessDeg, guessExt, guessLabel, guessDom };
}

function decodeIntervalQuestion(raw: string): QuizIntervalQuestion | null {
  const f = raw.split("\t");
  if (f.length !== 8) return null;
  const key = intIn(f[0], 0, 11);
  const questionMode = Object.values(TrainingMode).find((x) => x === f[1]);
  const semitones = intIn(f[2], 0, 12);
  const ascending = Kv.bool(f[3]);
  const step = optIntOf(0, 12)(f[4]);
  const guess = optIntOf(0, 12)(f[5]);
  const answered = Kv.bool(f[6]);
  const missRecorded = Kv.bool(f[7]);
  if (key === null || questionMode === undefined || semitones === null || ascending === null ||
      step === undefined || guess === undefined || answered === null || missRecorded === null) return null;
  return { key: key as PitchClass, questionMode, semitones, ascending, step, guess, answered, missRecorded };
}
