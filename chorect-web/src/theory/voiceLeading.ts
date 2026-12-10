// Voice-leading voicing picker, ported from theory/.../VoiceLeading.kt.
// bestPath chooses a whole progression at once (Viterbi, loop wrap-around, repeated chords
// keep their grip); pickMinMovement is the greedy one-step choice for live callers.

import { ChordShape } from "./chords";

/** What a string costs when one side is open (fret 0) and the other fretted. Mirror of Kotlin. */
export const OPEN_STRING_COST = 2;

/** How much more movement a repeated chord's earlier grip may cost and still be kept;
 *  changing grip costs this + 0.5, so a tie keeps the old grip. Mirror of Kotlin. */
export const REPEAT_GRIP_SLACK = 2;

/** Sum of per-string fret displacement + a fixed penalty per muted↔played string and a
 *  fixed small cost (never above the distance) per open↔fretted string. */
export function movementCost(prev: ChordShape, next: ChordShape, mutePenalty = 3, openCost = OPEN_STRING_COST): number {
  const n = Math.min(prev.frets.length, next.frets.length);
  let cost = 0;
  for (let s = 0; s < n; s++) {
    const a = prev.frets[s];
    const b = next.frets[s];
    if (a === null && b === null) cost += 0;
    else if (a === null || b === null) cost += mutePenalty;
    else if (a === b) cost += 0;
    else if (a === 0 || b === 0) cost += Math.min(openCost, Math.abs(a - b));
    else cost += Math.abs(a - b);
  }
  return cost;
}

/** Index of the candidate voicing closest to [prev] by movement cost. */
export function pickMinMovement(prev: ChordShape, candidates: ReadonlyArray<ChordShape>): number {
  if (candidates.length === 0) return 0;
  let best = 0;
  let bestCost = movementCost(prev, candidates[0]);
  for (let i = 1; i < candidates.length; i++) {
    const cst = movementCost(prev, candidates[i]);
    if (cst < bestCost) { bestCost = cst; best = i; }
  }
  return best;
}

/** Total movement of a chosen path; nulls are skipped; a loop pays last → first. */
export function pathCost(path: ReadonlyArray<ChordShape | null>, loop = false): number {
  const ps = path.filter((p): p is ChordShape => p !== null);
  let c = 0;
  for (let i = 1; i < ps.length; i++) c += movementCost(ps[i - 1], ps[i]);
  if (loop && ps.length > 1) c += movementCost(ps[ps.length - 1], ps[0]);
  return c;
}

function sameFrets(a: ReadonlyArray<number | null>, b: ReadonlyArray<number | null>): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

/**
 * Least-total-movement voicing for every bar (Viterbi). Mirror of Kotlin VoiceLeading.bestPath.
 * An empty candidate list = no playable voicing (null; movement carries across it).
 * `fixedFirst` pins the first non-empty bar; `keys` (chord identity per bar) makes a chord
 * that comes back keep its first grip unless that costs more than REPEAT_GRIP_SLACK extra.
 */
export function bestPath(
  candidates: ReadonlyArray<ReadonlyArray<ChordShape>>,
  loop = false,
  fixedFirst: number | null = null,
  keys: ReadonlyArray<string> | null = null,
): (number | null)[] {
  const bars: number[] = [];
  candidates.forEach((c, i) => { if (c.length > 0) bars.push(i); });
  const out: (number | null)[] = candidates.map(() => null);
  if (bars.length === 0) return out;
  let path = viterbi(candidates, bars, loop, fixedFirst, null);
  if (keys !== null) {
    // The repeat rule is not Markov, so iterate until the path is stable (max 4 passes).
    let iter = 0;
    while (iter++ < 4) {
      const ref = new Map<string, ReadonlyArray<number | null>>();
      const penalty: (number[] | null)[] = bars.map((bar, k) => {
        const first = ref.get(keys[bar]);
        if (first === undefined) {
          ref.set(keys[bar], candidates[bar][path[k]].frets);
          return null;
        }
        return candidates[bar].map((c) => (sameFrets(c.frets, first) ? 0 : REPEAT_GRIP_SLACK + 0.5));
      });
      const next = viterbi(candidates, bars, loop, fixedFirst, penalty);
      if (next.every((v, i) => v === path[i])) break;
      path = next;
    }
  }
  bars.forEach((bar, k) => { out[bar] = path[k]; });
  return out;
}

function viterbi(
  candidates: ReadonlyArray<ReadonlyArray<ChordShape>>,
  bars: ReadonlyArray<number>,
  loop: boolean,
  fixedFirst: number | null,
  unary: ReadonlyArray<number[] | null> | null,
): number[] {
  const m = bars.length;
  const firstCands = candidates[bars[0]];
  const starts: number[] = fixedFirst !== null
    ? [Math.min(Math.max(fixedFirst, 0), firstCands.length - 1)]
    : firstCands.map((_, i) => i);
  const u = (k: number, c: number): number => {
    const row = unary === null ? null : unary[k];
    return row === null ? 0 : row[c];
  };
  const closed = loop && m > 1;
  const groups: number[][] = closed ? starts.map((s) => [s]) : [starts];
  let bestTotal = Infinity;
  let best: number[] = bars.map((_, k) => (k === 0 ? starts[0] : 0));
  for (const group of groups) {
    let cost: number[] = firstCands.map(() => Infinity);
    for (const s of group) cost[s] = u(0, s);
    const back: number[][] = bars.map((bar) => candidates[bar].map(() => 0));
    for (let k = 1; k < m; k++) {
      const prevC = candidates[bars[k - 1]];
      const curC = candidates[bars[k]];
      const nc: number[] = curC.map(() => Infinity);
      for (let j = 0; j < curC.length; j++) {
        let b = Infinity;
        let arg = 0;
        for (let i = 0; i < prevC.length; i++) {
          if (cost[i] === Infinity) continue;
          const c = cost[i] + movementCost(prevC[i], curC[j]);
          if (c < b) { b = c; arg = i; }
        }
        nc[j] = b + u(k, j);
        back[k][j] = arg;
      }
      cost = nc;
    }
    const lastC = candidates[bars[m - 1]];
    let endBest = Infinity;
    let endArg = 0;
    for (let j = 0; j < lastC.length; j++) {
      if (cost[j] === Infinity) continue;
      const wrap = closed ? movementCost(lastC[j], firstCands[group[0]]) : 0;
      if (cost[j] + wrap < endBest) { endBest = cost[j] + wrap; endArg = j; }
    }
    if (endBest < bestTotal) {
      bestTotal = endBest;
      const p: number[] = new Array<number>(m).fill(0);
      p[m - 1] = endArg;
      for (let k = m - 1; k >= 1; k--) p[k - 1] = back[k][p[k]];
      best = p;
    }
  }
  return best;
}
