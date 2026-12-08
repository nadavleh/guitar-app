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

/** "key=value" lines. Values must not contain a newline (callers escape or avoid them). */
object Kv {
    fun encode(m: Map<String, String>): String = m.entries.joinToString("\n") { "${it.key}=${it.value}" }

    fun decode(raw: String): Map<String, String> = raw.split("\n").mapNotNull { l ->
        val i = l.indexOf('=')
        if (i <= 0) null else l.substring(0, i) to l.substring(i + 1)
    }.toMap()

    /** All parts in one string: part key + U+001F + part text, parts joined by U+001E. */
    fun encodeParts(parts: Map<String, String>): String =
        parts.entries.joinToString("\u001E") { "${it.key}\u001F${it.value}" }

    fun decodeParts(raw: String): Map<String, String> = raw.split("\u001E").mapNotNull { p ->
        val i = p.indexOf('\u001F')
        if (i <= 0) null else p.substring(0, i) to p.substring(i + 1)
    }.toMap()

    fun bool(v: String?): Boolean? = when (v) { "1" -> true; "0" -> false; else -> null }
    fun b(v: Boolean) = if (v) "1" else "0"
    fun <E : Enum<E>> enumOf(v: String?, values: Array<E>): E? = values.firstOrNull { it.name == v }
}
