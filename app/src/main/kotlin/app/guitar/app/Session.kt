package app.guitar.app

/**
 * The saved app SESSION: the screen you were on and every screen's own choices, so the
 * app reopens exactly where you left it. Each screen's state holder is one [SessionPart]
 * that exports / imports "key=value" lines ([Kv]); AppState stores all parts in one
 * DataStore string and restores each part when its holder is created.
 *
 * Settings → Data → "Reset saved state" puts every part back to the values it had when
 * it was created (its [SessionPart.defaults]) — what a fresh launch shows. Statistics,
 * drill lists, interval misses, saved patterns and the older prefs (tuning, sound,
 * theme, tabs…) are NOT part of the session and are never reset by it.
 *
 * Mirror of chorect-web/src/app/session.ts (same part keys, same line format).
 */
class SessionPart(
    val key: String,
    val export: () -> String,
    val import: (String) -> Unit,
) {
    /** The holder's state at creation, before anything was restored. */
    val defaults: String = export()
}

// The "key=value" line codec (Kv) lives in the theory module (SessionCodecs.kt), with the
// pure session codecs it serves.
