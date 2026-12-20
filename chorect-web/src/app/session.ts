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

// The "key=value" line codec lives in the theory layer (sessionCodecs.ts) with the pure
// session codecs it serves; re-exported here so the state holders keep one import.
export { Kv } from "../theory";
