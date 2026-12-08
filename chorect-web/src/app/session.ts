// The saved app SESSION: the screen you were on and every screen's own choices, so the
// app reopens exactly where you left it. Each screen's state holder is one SessionPart
// that exports / imports "key=value" lines (Kv); AppState stores all parts in one
// localStorage string and ui.ts restores each part right after its holder is created.
//
// Settings → Data → "Reset saved state" puts every part back to the values it had when
// it was created (its `defaults`) — what a fresh launch shows. Statistics, drill lists,
// interval misses, saved patterns and the older prefs (tuning, sound, theme, tabs…) are
// NOT part of the session and are never reset by it.
//
// Mirror of app/.../Session.kt (same part keys, same line format).

export class SessionPart {
  /** The holder's state at creation, before anything was restored. */
  readonly defaults: string;

  constructor(
    readonly key: string,
    readonly exportFn: () => string,
    readonly importFn: (raw: string) => void,
  ) {
    this.defaults = exportFn();
  }
}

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

  /** Strict integer parse (like Kotlin toIntOrNull); null for anything else. */
  int(v: string | undefined): number | null {
    if (v === undefined || !/^-?\d+$/.test(v)) return null;
    const n = Number(v);
    return Number.isSafeInteger(n) ? n : null;
  },

  /** The member of a string set/enum whose value equals v, or null. */
  oneOf<T extends string>(v: string | undefined, values: readonly T[]): T | null {
    return v !== undefined && (values as readonly string[]).includes(v) ? (v as T) : null;
  },
};
