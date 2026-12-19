// The trouble drill: which chord moves the user gets wrong, and a list of progressions
// built around them. Integer-weighted, so it agrees exactly with the Kotlin twin.
//
// Mirror: theory/src/commonMain/kotlin/app/guitar/theory/TroubleDrill.kt.

import {
  IntervalMiss, Progression, TrainingMode, progressionKey, progressionFromKey,
  MAJOR_PROGRESSIONS, MINOR_PROGRESSIONS, MINOR_HARMONIC_PROGRESSIONS, III_FOCUS_PROGRESSIONS,
  THIRD_SIXTH_DRILL_PROGRESSIONS, THIRD_SIXTH_CONTRAST_DRILL,
} from "./eartraining";
import { Rng } from "./random";
import { Kv } from "./sessionCodecs";

/** One wrongly answered progression bar: the move into it (from → to, degrees 1..7 of
 *  the question's mode) and the degree answered instead. Bar 1's `from` is the last bar. */
export interface BarConfusion { major: boolean; from: number; to: number; guess: number; dateMillis: number }

/** One progression of the trouble list, its score and its weakest move (a move key). */
export interface TroubleItem { prog: Progression; score: number; topMove: string }

export const TROUBLE_MAX_KEPT = 500;
export const TROUBLE_LIST_SIZE = 10;
export const TROUBLE_CONFUSION_WEIGHT = 4;
export const TROUBLE_MISSED_PROGRESSION_WEIGHT = 1;
export const TROUBLE_INTERVAL_WEIGHT = 1;

const MAJOR_SEMIS = [0, 2, 4, 5, 7, 9, 11];
const MINOR_SEMIS = [0, 2, 3, 5, 7, 8, 10];
const MAJOR_ROMAN = ["I", "ii", "iii", "IV", "V", "vi", "vii°"];
const MINOR_ROMAN = ["i", "ii°", "bIII", "iv", "v", "bVI", "bVII"];

/** "major(1/0),from,to,guess,dateMillis" rows joined by ';'. */
export function encodeBarConfusions(list: ReadonlyArray<BarConfusion>): string {
  return list.map((c) => `${c.major ? 1 : 0},${c.from},${c.to},${c.guess},${c.dateMillis}`).join(";");
}

export function decodeBarConfusions(raw: string): BarConfusion[] {
  const out: BarConfusion[] = [];
  for (const row of raw.split(";")) {
    const f = row.split(",");
    if (f.length !== 5) continue;
    const major = f[0] === "1" ? true : f[0] === "0" ? false : null;
    const deg = (s: string): number | null => { const v = Kv.int(s); return v !== null && v >= 1 && v <= 7 ? v : null; };
    const from = deg(f[1]), to = deg(f[2]), guess = deg(f[3]);
    const date = /^\d+$/.test(f[4]) ? Number(f[4]) : null;
    if (major === null || from === null || to === null || guess === null || date === null || !Number.isSafeInteger(date)) continue;
    out.push({ major, from, to, guess, dateMillis: date });
  }
  return out;
}

/** `list` plus `c`, keeping only the newest TROUBLE_MAX_KEPT. */
export function appendBarConfusion(list: ReadonlyArray<BarConfusion>, c: BarConfusion): BarConfusion[] {
  return [...list, c].slice(-TROUBLE_MAX_KEPT);
}

/** The confusions of one answered question: every bar whose degree guess is wrong. */
export function barConfusionsOf(prog: Progression, guesses: ReadonlyArray<number | null>, dateMillis: number): BarConfusion[] {
  const d = prog.degrees;
  const out: BarConfusion[] = [];
  d.forEach((to, i) => {
    const g = guesses[i] ?? null;
    if (g === null || g === to) return;
    out.push({ major: prog.mode === TrainingMode.Major, from: d[(i + d.length - 1) % d.length], to, guess: g, dateMillis });
  });
  return out;
}

export function troubleMoveKey(major: boolean, from: number, to: number): string {
  return `${major ? "maj" : "min"}:${from}>${to}`;
}

/** "I → vi" for a move key. */
export function troubleMoveLabel(key: string): string {
  const m = /^(maj|min):([1-7])>([1-7])$/.exec(key);
  if (!m) return key;
  const roman = m[1] === "maj" ? MAJOR_ROMAN : MINOR_ROMAN;
  return `${roman[Number(m[2]) - 1]} → ${roman[Number(m[3]) - 1]}`;
}

/** The moves a looped progression plays, wrap-around included; a repeated chord is no move. */
export function troubleMoves(p: Progression): string[] {
  const d = p.degrees;
  const out: string[] = [];
  d.forEach((from, i) => {
    const to = d[(i + 1) % d.length];
    if (from !== to) out.push(troubleMoveKey(p.mode === TrainingMode.Major, from, to));
  });
  return out;
}

function rootMotion(major: boolean, from: number, to: number): number {
  const s = major ? MAJOR_SEMIS : MINOR_SEMIS;
  return (((s[to - 1] - s[from - 1]) % 12) + 12) % 12;
}

/** Weight per move key, keys in the order their first evidence was met. */
export function troubleMoveWeights(
  confusions: ReadonlyArray<BarConfusion>,
  missedProgressions: ReadonlyArray<readonly [string, number]>,
  intervalMisses: ReadonlyArray<IntervalMiss>,
): Map<string, number> {
  const w = new Map<string, number>();
  const add = (k: string, v: number): void => { w.set(k, (w.get(k) ?? 0) + v); };
  for (const c of confusions) if (c.from !== c.to) add(troubleMoveKey(c.major, c.from, c.to), TROUBLE_CONFUSION_WEIGHT);
  for (const [k, count] of missedProgressions) {
    const p = progressionFromKey(k);
    if (!p || count <= 0) continue;
    for (const m of troubleMoves(p)) add(m, TROUBLE_MISSED_PROGRESSION_WEIGHT * count);
  }
  for (const miss of intervalMisses) {
    const up = ((((miss.ascending ? miss.asked : -miss.asked) % 12) + 12) % 12);
    if (up === 0) continue;
    for (const major of [true, false]) for (let from = 1; from <= 7; from++) for (let to = 1; to <= 7; to++) {
      if (from !== to && rootMotion(major, from, to) === up) add(troubleMoveKey(major, from, to), TROUBLE_INTERVAL_WEIGHT);
    }
  }
  return w;
}

/** The curated progressions the drill may use, deduplicated, honouring the mode flags. */
export function troubleCandidates(includeMajor: boolean, includeMinor: boolean): Progression[] {
  const all = [...MAJOR_PROGRESSIONS, ...MINOR_PROGRESSIONS, ...MINOR_HARMONIC_PROGRESSIONS, ...III_FOCUS_PROGRESSIONS,
    ...THIRD_SIXTH_DRILL_PROGRESSIONS, ...THIRD_SIXTH_CONTRAST_DRILL];
  const seen = new Set<string>();
  return all.filter((p) => {
    const ok = p.mode === TrainingMode.Major ? includeMajor : includeMinor;
    const k = progressionKey(p);
    if (!ok || seen.has(k)) return false;
    seen.add(k);
    return true;
  });
}

/** The `size` candidates that train the weak moves most; ties keep candidate order. */
export function buildTroubleList(weights: ReadonlyMap<string, number>, candidates: ReadonlyArray<Progression>, size = TROUBLE_LIST_SIZE): TroubleItem[] {
  const items: TroubleItem[] = [];
  for (const p of candidates) {
    const ms = troubleMoves(p);
    const score = ms.reduce((a, m) => a + (weights.get(m) ?? 0), 0);
    if (score <= 0) continue;
    let top = ms[0];
    for (const m of ms) if ((weights.get(m) ?? 0) > (weights.get(top) ?? 0)) top = m;
    items.push({ prog: p, score, topMove: top });
  }
  return items.sort((a, b) => b.score - a.score).slice(0, size);   // Array.sort is stable
}

/** Weighted draw by score, not repeating `lastKey` when there is a choice. */
export function pickTroubleItem(items: ReadonlyArray<TroubleItem>, lastKey: string | null, rng: Rng): TroubleItem | null {
  if (items.length === 0) return null;
  const usable = items.length >= 2 ? items.filter((it) => progressionKey(it.prog) !== lastKey) : [...items];
  let r = rng.int(usable.reduce((a, e) => a + e.score, 0));
  for (const e of usable) { if (r < e.score) return e; r -= e.score; }
  return usable[usable.length - 1];
}
