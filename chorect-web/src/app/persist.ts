// Pure persistence helpers for AppState's localStorage blob (review findings E1, E2,
// E3, E6). No DOM and no localStorage access of their own, so test/verify can import
// and pin them under Node.
//
// - E1: every field loads under its own guard (applyFields); a failure no longer
//   aborts the rest of the load, and the raw blob is copied to `<key>.bak`.
// - E6: map-valued fields decode entry by entry (decodeEntries); an entry this build
//   cannot read is kept RAW and written back unchanged (withKept), never dropped.
//   Fields this build does not know (a newer version's) are kept the same way.
//   Kotlin twin: theory/.../PersistedEntries.kt (edits the raw text instead).
// - E2: saves are debounced (DebouncedSaver) and guarded (safeSetItem).

/** Version of the persisted blob's layout. Bump when a field changes meaning. */
export const SCHEMA_VERSION = 1;

/** Where the raw blob is copied when a load hit anything it could not read. */
export const backupKey = (key: string): string => `${key}.bak`;

export type StoredBlob = Record<string, unknown>;

export function isRecord(v: unknown): v is Record<string, unknown> {
  return typeof v === "object" && v !== null && !Array.isArray(v);
}

function hasOwn(o: object, k: string): boolean {
  return Object.prototype.hasOwnProperty.call(o, k);
}

/** The stored JSON object, or null when the text is not JSON or not an object. */
export function parseBlob(raw: string): StoredBlob | null {
  try {
    const v: unknown = JSON.parse(raw);
    return isRecord(v) ? v : null;
  } catch {
    return null;
  }
}

/** Run the applier of every field present in `blob`, each under its own try, so one
 *  malformed value cannot stop the others from loading. Returns the fields that threw. */
export function applyFields(blob: StoredBlob, appliers: Readonly<Record<string, (v: unknown) => void>>): string[] {
  const failed: string[] = [];
  for (const name of Object.keys(appliers)) {
    if (!hasOwn(blob, name)) continue;
    try {
      appliers[name](blob[name]);
    } catch {
      failed.push(name);
    }
  }
  return failed;
}

/** Decode a map-valued field entry by entry: `put` gets every entry `decode` accepts;
 *  the ones it rejects (null or a throw) are returned RAW, to be written back
 *  unchanged by `withKept`. Throws when the field is not an object at all. */
export function decodeEntries<T>(
  v: unknown,
  decode: (x: unknown) => T | null,
  put: (k: string, t: T) => void,
): Record<string, unknown> {
  if (!isRecord(v)) throw new Error("not an object");
  const kept: Record<string, unknown> = {};
  for (const k of Object.keys(v)) {
    let t: T | null;
    try {
      t = decode(v[k]);
    } catch {
      t = null;
    }
    if (t === null) kept[k] = v[k];
    else put(k, t);
  }
  return kept;
}

/** Same for an array-valued field: accepted rows and rejected (kept raw) rows. */
export function decodeRows<T>(v: unknown, decode: (x: unknown) => T | null): { rows: T[]; kept: unknown[] } {
  if (!Array.isArray(v)) throw new Error("not an array");
  const rows: T[] = [];
  const kept: unknown[] = [];
  for (const x of v as unknown[]) {
    let t: T | null;
    try {
      t = decode(x);
    } catch {
      t = null;
    }
    if (t === null) kept.push(x);
    else rows.push(t);
  }
  return { rows, kept };
}

/** `current` plus every kept raw entry whose key `current` does not hold (a key the
 *  user has since saved again is theirs, not the old unreadable one). */
export function withKept(
  current: Readonly<Record<string, unknown>>,
  kept: Readonly<Record<string, unknown>> | undefined,
): Record<string, unknown> {
  const out: Record<string, unknown> = { ...current };
  if (kept) for (const k of Object.keys(kept)) if (!hasOwn(out, k)) out[k] = kept[k];
  return out;
}

/** The fields of `blob` not in `known`, so a save does not erase what a newer
 *  version stored (e.g. after going back to an older build). */
export function unknownFields(blob: StoredBlob, known: ReadonlySet<string>): StoredBlob {
  const out: StoredBlob = {};
  for (const k of Object.keys(blob)) if (!known.has(k)) out[k] = blob[k];
  return out;
}

/** localStorage.setItem that never throws (quota exceeded, private modes). */
export function safeSetItem(storage: { setItem(key: string, value: string): void }, key: string, value: string): boolean {
  try {
    storage.setItem(key, value);
    return true;
  } catch {
    return false;
  }
}

/** Timer seam so verify can drive the debounce without real time. */
export interface Timers {
  set(fn: () => void, ms: number): unknown;
  clear(handle: unknown): void;
}

export const browserTimers: Timers = {
  set: (fn, ms) => setTimeout(fn, ms),
  clear: (handle) => clearTimeout(handle as number),
};

/** Coalesces saves: `schedule()` writes once, `delayMs` after the last call;
 *  `flush()` writes now if anything is pending (pagehide); `cancel()` drops it. */
export class DebouncedSaver {
  private handle: unknown = null;
  private dirty = false;
  private readonly write: () => void;
  private readonly delayMs: number;
  private readonly timers: Timers;

  constructor(write: () => void, delayMs: number, timers: Timers = browserTimers) {
    this.write = write;
    this.delayMs = delayMs;
    this.timers = timers;
  }

  get pending(): boolean {
    return this.dirty;
  }

  schedule(): void {
    this.dirty = true;
    if (this.handle !== null) this.timers.clear(this.handle);
    this.handle = this.timers.set(() => this.flush(), this.delayMs);
  }

  flush(): void {
    const was = this.dirty;
    this.cancel();
    if (was) this.write();
  }

  cancel(): void {
    if (this.handle !== null) this.timers.clear(this.handle);
    this.handle = null;
    this.dirty = false;
  }
}
