// One versioned JSON file holding ALL of a user's data (review finding E7). Twin of
// theory/.../UserDataBundle.kt: the SAME file format, rules, summary and merges, so an
// export from one platform imports on the other. Both read the shared fixture
// tools/fixtures/user-data-v1.json in their tests and must reproduce it byte for byte.
//
// Sections carry the canonical cross-platform form of their entries:
//  - savedBeats: name -> SavedBeat encoding; drumBlocks / userPhrases: the "name=..." line
//  - customTunings: name -> MIDI numbers of the open strings, low string first
//  - drumVolumes: key -> 0..1; challengeScores: {score,total,durationMs,dateMillis,kind}
//  - progressionMistakes: key -> count; progressionMistakeTakes: key -> MissedTake encoding
//  - intervalMisses: the encodeIntervalMisses string
//  - settings: raw JSON (keys listed in the Kotlin twin's header), read by each app
// An entry this build cannot read is KEPT raw and written back, never dropped, but not
// imported. Unknown keys are carried the same way. A newer format version is rejected.

import { IntervalMiss, decodeIntervalMisses, encodeIntervalMisses, INTERVAL_MISSES_MAX_KEPT } from "./eartraining";

export const USER_DATA_FORMAT = "chorect-user-data";
export const USER_DATA_VERSION = 1;

export const USER_DATA_SECTIONS: readonly string[] = [
  "settings", "customTunings", "savedBeats", "drumBlocks", "userPhrases", "drumVolumes",
  "challengeScores", "progressionMistakes", "progressionMistakeTakes", "intervalMisses",
];

export interface ScoreRow { score: number; total: number; durationMs: number; dateMillis: number; kind: string }

export interface UserData {
  exportedAt: string;
  app: string;
  settings: Record<string, unknown>;
  customTunings: Record<string, number[]>;
  savedBeats: Record<string, string>;
  drumBlocks: Record<string, string>;
  userPhrases: Record<string, string>;
  drumVolumes: Record<string, number>;
  challengeScores: ScoreRow[];
  progressionMistakes: Record<string, number>;
  progressionMistakeTakes: Record<string, string>;
  intervalMisses: string;
  /** Map-section entries this build could not read, raw, by section. */
  kept: Record<string, Record<string, unknown>>;
  /** challengeScores rows this build could not read, raw. */
  keptScores: unknown[];
  /** Unknown data sections, raw. */
  extraData: Record<string, unknown>;
  /** Unknown top-level fields, raw. */
  extra: Record<string, unknown>;
}

export type DecodedUserData = { ok: true; data: UserData } | { ok: false; message: string };

export function emptyUserData(): UserData {
  return {
    exportedAt: "", app: "", settings: {}, customTunings: {}, savedBeats: {}, drumBlocks: {},
    userPhrases: {}, drumVolumes: {}, challengeScores: [], progressionMistakes: {},
    progressionMistakeTakes: {}, intervalMisses: "", kept: {}, keptScores: [], extraData: {}, extra: {},
  };
}

/** Entries the file holds that this build will not import. */
export function skippedCount(d: UserData): number {
  let n = d.keptScores.length;
  for (const k of Object.keys(d.kept)) n += Object.keys(d.kept[k]).length;
  return n;
}

// ---------- validation of single entries (same rules as the Kotlin twin) ----------

function isObj(v: unknown): v is Record<string, unknown> {
  return typeof v === "object" && v !== null && !Array.isArray(v);
}
function noneOf(s: string, chars: string): boolean {
  for (const c of s) if (chars.includes(c)) return false;
  return true;
}
function whole(v: unknown): number | null {
  return typeof v === "number" && Number.isFinite(v) && Math.floor(v) === v && Math.abs(v) < 9e15 ? v : null;
}
function isBlank(s: string): boolean {
  return s.trim().length === 0;
}

function tuningOf(k: string, v: unknown): number[] | null {
  if (isBlank(k) || !noneOf(k, "|;")) return null;
  if (!Array.isArray(v) || v.length === 0 || v.length > 12) return null;
  const out: number[] = [];
  for (const n of v as unknown[]) {
    const w = whole(n);
    if (w === null || w < 0 || w > 127) return null;
    out.push(w);
  }
  return out;
}
function beatOf(k: string, v: unknown): string | null {
  if (k.length === 0 || k.trim() !== k || !noneOf(k, "=;|,~\n\r")) return null;
  return typeof v === "string" && v.length > 0 && noneOf(v, "\n\r") ? v : null;
}
function namedLineOf(k: string, v: unknown): string | null {
  if (k.length === 0 || !noneOf(k, "=\n\r")) return null;
  return typeof v === "string" && v.startsWith(k + "=") && noneOf(v, "\n\r") ? v : null;
}
function plainKey(k: string): boolean {
  return k.length > 0 && noneOf(k, "=;\n\r");
}
function volumeOf(k: string, v: unknown): number | null {
  return plainKey(k) && typeof v === "number" && v >= 0 && v <= 1 ? v : null;
}
function mistakeOf(k: string, v: unknown): number | null {
  const w = whole(v);
  return plainKey(k) && w !== null && w >= 1 && w <= 1_000_000 ? w : null;
}
function takeOf(k: string, v: unknown): string | null {
  return plainKey(k) && typeof v === "string" && v.length > 0 && noneOf(v, "=;\n\r") ? v : null;
}
function scoreOf(v: unknown): ScoreRow | null {
  if (!isObj(v)) return null;
  const score = whole(v.score), total = whole(v.total), durationMs = whole(v.durationMs), dateMillis = whole(v.dateMillis);
  if (score === null || total === null || durationMs === null || dateMillis === null) return null;
  let kind: string;
  if (v.kind === undefined || v.kind === null) kind = "progression";
  else if (typeof v.kind === "string") kind = v.kind;
  else return null;
  if (score < 0 || score > 100_000 || total < 0 || total > 100_000 || kind.length === 0 || !noneOf(kind, ",;")) return null;
  return { score, total, durationMs, dateMillis, kind };
}

// ---------- decode / encode ----------

const TOP_KEYS: readonly string[] = ["format", "version", "exportedAt", "app", "data"];

export function decodeUserData(text: string): DecodedUserData {
  let root: unknown;
  try {
    root = JSON.parse(text);
  } catch {
    return { ok: false, message: "Not a Chorect data file (not valid JSON)." };
  }
  if (!isObj(root) || root.format !== USER_DATA_FORMAT) return { ok: false, message: "Not a Chorect data file." };
  const version = whole(root.version);
  if (version === null) return { ok: false, message: "Not a Chorect data file (no version)." };
  if (version > USER_DATA_VERSION) {
    return { ok: false, message: `This file was made by a newer version of Chorect (data format ${version}). Update the app to import it.` };
  }
  if (version < 1) return { ok: false, message: "Not a Chorect data file (bad version)." };
  const data = root.data;
  if (!isObj(data)) return { ok: false, message: "Not a Chorect data file (no data)." };
  for (const s of USER_DATA_SECTIONS) {
    const v = data[s];
    if (v === undefined || v === null) continue;
    const good = s === "challengeScores" ? Array.isArray(v) : s === "intervalMisses" ? typeof v === "string" : isObj(v);
    if (!good) return { ok: false, message: `Not a Chorect data file (section "${s}" is malformed).` };
  }
  const d = emptyUserData();
  const section = <T>(name: string, read: (k: string, v: unknown) => T | null): Record<string, T> => {
    const out: Record<string, T> = {};
    const bad: Record<string, unknown> = {};
    const src = data[name];
    if (isObj(src)) {
      for (const k of Object.keys(src)) {
        const t = read(k, src[k]);
        if (t === null) bad[k] = src[k];
        else out[k] = t;
      }
    }
    if (Object.keys(bad).length > 0) d.kept[name] = bad;
    return out;
  };
  d.exportedAt = typeof root.exportedAt === "string" ? root.exportedAt : "";
  d.app = typeof root.app === "string" ? root.app : "";
  d.settings = isObj(data.settings) ? data.settings : {};
  d.customTunings = section("customTunings", tuningOf);
  d.savedBeats = section("savedBeats", beatOf);
  d.drumBlocks = section("drumBlocks", namedLineOf);
  d.userPhrases = section("userPhrases", namedLineOf);
  d.drumVolumes = section("drumVolumes", volumeOf);
  if (Array.isArray(data.challengeScores)) {
    for (const r of data.challengeScores as unknown[]) {
      const s = scoreOf(r);
      if (s === null) d.keptScores.push(r);
      else d.challengeScores.push(s);
    }
  }
  d.progressionMistakes = section("progressionMistakes", mistakeOf);
  d.progressionMistakeTakes = section("progressionMistakeTakes", takeOf);
  d.intervalMisses = typeof data.intervalMisses === "string" ? data.intervalMisses : "";
  for (const k of Object.keys(data)) if (!USER_DATA_SECTIONS.includes(k)) d.extraData[k] = data[k];
  for (const k of Object.keys(root)) if (!TOP_KEYS.includes(k)) d.extra[k] = root[k];
  return { ok: true, data: d };
}

/** Pretty-printed JSON, byte-identical to the Kotlin twin's MiniJson.write. */
export function encodeUserData(d: UserData): string {
  const withKept = <T>(name: string, m: Readonly<Record<string, T>>): Record<string, unknown> => {
    const out: Record<string, unknown> = { ...m };
    const kept = d.kept[name];
    if (kept) for (const k of Object.keys(kept)) if (!(k in out)) out[k] = kept[k];
    return out;
  };
  const data: Record<string, unknown> = {
    settings: d.settings,
    customTunings: withKept("customTunings", d.customTunings),
    savedBeats: withKept("savedBeats", d.savedBeats),
    drumBlocks: withKept("drumBlocks", d.drumBlocks),
    userPhrases: withKept("userPhrases", d.userPhrases),
    drumVolumes: withKept("drumVolumes", d.drumVolumes),
    challengeScores: [
      ...d.challengeScores.map((r) => ({ score: r.score, total: r.total, durationMs: r.durationMs, dateMillis: r.dateMillis, kind: r.kind })),
      ...d.keptScores,
    ],
    progressionMistakes: withKept("progressionMistakes", d.progressionMistakes),
    progressionMistakeTakes: withKept("progressionMistakeTakes", d.progressionMistakeTakes),
    intervalMisses: d.intervalMisses,
  };
  for (const k of Object.keys(d.extraData)) if (!(k in data)) data[k] = d.extraData[k];
  const root: Record<string, unknown> = {
    format: USER_DATA_FORMAT, version: USER_DATA_VERSION, exportedAt: d.exportedAt, app: d.app, data,
  };
  for (const k of Object.keys(d.extra)) if (!(k in root)) root[k] = d.extra[k];
  return JSON.stringify(root, null, 2);
}

// ---------- summary + merge helpers ----------

function count(n: number, one: string, many: string): string {
  return `${n} ${n === 1 ? one : many}`;
}

/** "2 beats, 1 tuning, settings imported (1 unreadable entry skipped)". */
export function userDataSummary(d: UserData): string {
  const parts: string[] = [];
  const add = (n: number, one: string, many: string): void => { if (n > 0) parts.push(count(n, one, many)); };
  add(Object.keys(d.savedBeats).length, "beat", "beats");
  add(Object.keys(d.drumBlocks).length, "block", "blocks");
  add(Object.keys(d.userPhrases).length, "phrase", "phrases");
  add(Object.keys(d.customTunings).length, "tuning", "tunings");
  add(d.challengeScores.length, "score", "scores");
  add(Object.keys(d.progressionMistakes).length, "drill item", "drill items");
  add(Object.keys(d.progressionMistakeTakes).length, "drill take", "drill takes");
  add(decodeIntervalMisses(d.intervalMisses).length, "interval miss", "interval misses");
  add(Object.keys(d.drumVolumes).length, "mixer level", "mixer levels");
  if (Object.keys(d.settings).length > 0) parts.push("settings");
  let s = parts.length === 0 ? "Nothing imported" : parts.join(", ") + " imported";
  const skipped = skippedCount(d);
  if (skipped > 0) s += ` (${count(skipped, "unreadable entry", "unreadable entries")} skipped)`;
  return s;
}

function scoreKey(r: ScoreRow): string {
  return `${r.score},${r.total},${r.durationMs},${r.dateMillis},${r.kind}`;
}

/** Scores merged: exact duplicates once, then the best `maxPerKind` of each kind
 *  (score desc, time asc), kinds in order of first appearance. */
export function mergeScores(existing: readonly ScoreRow[], incoming: readonly ScoreRow[], maxPerKind = 10): ScoreRow[] {
  const seen = new Set<string>();
  const byKind = new Map<string, ScoreRow[]>();
  for (const r of [...existing, ...incoming]) {
    const key = scoreKey(r);
    if (seen.has(key)) continue;
    seen.add(key);
    const rows = byKind.get(r.kind);
    if (rows) rows.push(r);
    else byKind.set(r.kind, [r]);
  }
  const out: ScoreRow[] = [];
  for (const rows of byKind.values()) {
    out.push(...rows.slice().sort((a, b) => b.score - a.score || a.durationMs - b.durationMs).slice(0, maxPerKind));
  }
  return out;
}

/** Interval misses merged: rows not already held are added, all ordered by date (stable),
 *  trimmed to the newest INTERVAL_MISSES_MAX_KEPT. */
export function mergeIntervalMisses(existing: string, incoming: string): string {
  const seen = new Set<string>();
  const all: IntervalMiss[] = [];
  for (const m of [...decodeIntervalMisses(existing), ...decodeIntervalMisses(incoming)]) {
    const key = encodeIntervalMisses([m]);
    if (seen.has(key)) continue;
    seen.add(key);
    all.push(m);
  }
  all.sort((a, b) => a.dateMillis - b.dateMillis);
  return encodeIntervalMisses(all.slice(-INTERVAL_MISSES_MAX_KEPT));
}

/** "chorect-data-2026-12-10.json" for an ISO date "2026-12-10...". */
export function userDataFileName(isoDate: string): string {
  return `chorect-data-${isoDate.slice(0, 10)}.json`;
}
