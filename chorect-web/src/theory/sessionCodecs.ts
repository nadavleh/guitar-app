// The "key=value" line format every screen's saved SESSION part uses (see app/session.ts),
// plus the pure session codecs of the drum looper, the block player and the cavaquinho
// progression looper — lifted out of their state classes so restore rules (validation,
// clamping) are checkable and identical on both platforms (review G1).
//
// Each decode returns a patch: a field is null when its line is missing or invalid, and
// the state then keeps its current value.
//
// Mirror of Kotlin theory/.../SessionCodecs.kt.

import { QUALITIES } from "./chords";
import { cavaqSequenceById } from "./cavaqSequences";
import { SwingModel } from "./percussion";

const LINE_SEP = "\n";
const PART_SEP = "\u001E";
const KEY_SEP = "\u001F";

/** "key=value" lines. Values must not contain a newline (callers escape or avoid them). */
export const Kv = {
  encode(m: Readonly<Record<string, string>>): string {
    return Object.entries(m).map(([k, v]) => `${k}=${v}`).join(LINE_SEP);
  },

  decode(raw: string): Map<string, string> {
    const out = new Map<string, string>();
    for (const l of raw.split(LINE_SEP)) {
      const i = l.indexOf("=");
      if (i > 0) out.set(l.substring(0, i), l.substring(i + 1));
    }
    return out;
  },

  /** All parts in one string: part key + U+001F + part text, parts joined by U+001E. */
  encodeParts(parts: ReadonlyMap<string, string>): string {
    return [...parts.entries()].map(([k, v]) => `${k}${KEY_SEP}${v}`).join(PART_SEP);
  },

  decodeParts(raw: string): Map<string, string> {
    const out = new Map<string, string>();
    if (!raw) return out;
    for (const p of raw.split(PART_SEP)) {
      const i = p.indexOf(KEY_SEP);
      if (i > 0) out.set(p.substring(0, i), p.substring(i + 1));
    }
    return out;
  },

  bool(v: string | undefined): boolean | null {
    return v === "1" ? true : v === "0" ? false : null;
  },

  b(v: boolean): string { return v ? "1" : "0"; },

  /** Strict integer parse ("-?digits", like Kotlin Kv.int); null for anything else,
   *  including values outside a 32-bit Int (Kotlin's toIntOrNull range). */
  int(v: string | undefined): number | null {
    if (v === undefined || !/^-?\d+$/.test(v)) return null;
    const n = Number(v);
    return Number.isSafeInteger(n) && n >= -2147483648 && n <= 2147483647 ? n : null;
  },

  /** The member of a string set/enum whose value equals v, or null. */
  oneOf<T extends string>(v: string | undefined, values: readonly T[]): T | null {
    return v !== undefined && (values as readonly string[]).includes(v) ? (v as T) : null;
  },
};

const clamp = (v: number, lo: number, hi: number): number => Math.min(Math.max(v, lo), hi);

// ---- drum looper ----

/** The drum looper's saved session. `beat` is the encoded beat (encodeBeatPatterns);
 *  `lockLandscape` is Android-only (null = not saved). */
export interface SambaSession {
  beat: string;
  name: string | null;
  bpm: number;
  swing: number;
  swingModel: SwingModel;
  metronome: boolean;
  lockLandscape: boolean | null;
  trackModels: ReadonlyMap<string, SwingModel>;
}

export interface SambaSessionPatch {
  beat: string | null;
  /** The raw "name" line: null = no line (keep), "" = no name loaded. */
  name: string | null;
  bpm: number | null;
  swing: number | null;
  swingModel: SwingModel | null;
  metronome: boolean | null;
  lockLandscape: boolean | null;
  /** Null = no line (keep); otherwise REPLACES the per-track models. */
  trackModels: Map<string, SwingModel> | null;
}

export const SAMBA_SESSION_BPM_MIN = 10;
export const SAMBA_SESSION_BPM_MAX = 300;

export function encodeSambaSession(s: SambaSession): string {
  const m: Record<string, string> = {
    beat: s.beat, name: s.name ?? "", bpm: `${s.bpm}`, swing: `${s.swing}`,
    swingModel: s.swingModel, metro: Kv.b(s.metronome),
  };
  if (s.lockLandscape !== null) m.land = Kv.b(s.lockLandscape);
  m.trackModels = [...s.trackModels.entries()].map(([k, v]) => `${k}:${v}`).join(",");
  return Kv.encode(m);
}

export function decodeSambaSession(raw: string): SambaSessionPatch {
  const m = Kv.decode(raw);
  const models = Object.values(SwingModel) as SwingModel[];
  const tm = m.get("trackModels");
  let trackModels: Map<string, SwingModel> | null = null;
  if (tm !== undefined) {
    trackModels = new Map();
    for (const e of tm.split(",")) {
      const i = e.indexOf(":");
      if (i <= 0) continue;
      const v = Kv.oneOf(e.substring(i + 1), models);
      if (v !== null) trackModels.set(e.substring(0, i), v);
    }
  }
  const bpm = Kv.int(m.get("bpm"));
  const swing = Kv.int(m.get("swing"));
  return {
    beat: m.get("beat") ?? null,
    name: m.get("name") ?? null,
    bpm: bpm === null ? null : clamp(bpm, SAMBA_SESSION_BPM_MIN, SAMBA_SESSION_BPM_MAX),
    swing: swing === null ? null : clamp(swing, 0, 100),
    swingModel: Kv.oneOf(m.get("swingModel"), models),
    metronome: Kv.bool(m.get("metro")),
    lockLandscape: Kv.bool(m.get("land")),
    trackModels,
  };
}

// ---- block player ----

export interface BlocksSession { bpm: number; metronome: boolean; countIn: boolean }
export interface BlocksSessionPatch { bpm: number | null; metronome: boolean | null; countIn: boolean | null }

export const BLOCKS_SESSION_BPM_MIN = 10;
export const BLOCKS_SESSION_BPM_MAX = 300;

export function encodeBlocksSession(s: BlocksSession): string {
  return Kv.encode({ bpm: `${s.bpm}`, metro: Kv.b(s.metronome), countIn: Kv.b(s.countIn) });
}

export function decodeBlocksSession(raw: string): BlocksSessionPatch {
  const m = Kv.decode(raw);
  const bpm = Kv.int(m.get("bpm"));
  return {
    bpm: bpm === null ? null : clamp(bpm, BLOCKS_SESSION_BPM_MIN, BLOCKS_SESSION_BPM_MAX),
    metronome: Kv.bool(m.get("metro")),
    countIn: Kv.bool(m.get("countIn")),
  };
}

// ---- cavaquinho progression looper ----

export interface CavaqProgSession {
  sequenceId: string; key: number; transpose: number; bpm: number;
  position: number; formRoot: number; formQuality: string;
}

/** `position` is NOT clamped here: its range depends on the restored sequence and key, so
 *  the state clamps it (cavaqProgClampPosition) after applying the rest. */
export interface CavaqProgSessionPatch {
  sequenceId: string | null; key: number | null; transpose: number | null; bpm: number | null;
  position: number | null; formRoot: number | null; formQuality: string | null;
}

export const CAVAQ_PROG_SESSION_BPM_MIN = 30;
export const CAVAQ_PROG_SESSION_BPM_MAX = 240;

export function encodeCavaqProgSession(s: CavaqProgSession): string {
  return Kv.encode({
    seq: s.sequenceId, key: `${s.key}`, transpose: `${s.transpose}`, bpm: `${s.bpm}`,
    pos: `${s.position}`, formRoot: `${s.formRoot}`, formQ: s.formQuality,
  });
}

export function decodeCavaqProgSession(raw: string): CavaqProgSessionPatch {
  const m = Kv.decode(raw);
  const seq = m.get("seq");
  const key = Kv.int(m.get("key"));
  const bpm = Kv.int(m.get("bpm"));
  const formRoot = Kv.int(m.get("formRoot"));
  const formQ = m.get("formQ");
  return {
    sequenceId: seq !== undefined && cavaqSequenceById(seq) ? seq : null,
    key: key !== null && key >= 0 && key <= 11 ? key : null,
    transpose: Kv.int(m.get("transpose")),
    bpm: bpm === null ? null : clamp(bpm, CAVAQ_PROG_SESSION_BPM_MIN, CAVAQ_PROG_SESSION_BPM_MAX),
    position: Kv.int(m.get("pos")),
    formRoot: formRoot !== null && formRoot >= 0 && formRoot <= 11 ? formRoot : null,
    formQuality: formQ !== undefined && (formQ === "" || QUALITIES.has(formQ)) ? formQ : null,
  };
}

/** A restored position, clamped to the `count` positions the sequence offers. */
export function cavaqProgClampPosition(position: number, count: number): number {
  return clamp(position, 0, Math.max(count, 1) - 1);
}
