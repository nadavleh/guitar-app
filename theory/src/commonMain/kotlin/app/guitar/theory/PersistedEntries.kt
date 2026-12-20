package app.guitar.theory

/**
 * Edit a persisted list of "key<delim>value" entries WITHOUT decoding it.
 *
 * Saved beats, custom tunings, drum blocks and user phrases are stored as entries
 * joined by a separator. Editing them by decode -> modify -> encode silently drops
 * every entry the current build cannot decode (a codec regression, or an older APK
 * installed from releases/ reading a newer format): review finding E6. These
 * helpers work on the raw text instead, so an entry that is not touched is written
 * back byte-for-byte, whether or not this build understands it.
 *
 * Pure JVM, mirrored for the web in chorect-web/src/app/persist.ts (keptEntries).
 */
object PersistedEntries {

    /** The non-blank entries of [raw], in order. */
    fun entries(raw: String, sep: Char): List<String> =
        raw.split(sep).filter { it.isNotBlank() }

    /** The key of [entry] (text before the first [delim]), or null when it has none. */
    fun keyOf(entry: String, delim: Char): String? {
        val i = entry.indexOf(delim)
        return if (i > 0) entry.substring(0, i) else null
    }

    /**
     * Insert or replace the entry for [key] with [newEntry]. An existing entry keeps its
     * position (later duplicates of the same key are dropped); a new one is appended.
     * Every other entry, decodable or not, is kept unchanged.
     */
    fun upsert(raw: String, sep: Char, delim: Char, key: String, newEntry: String): String {
        val out = ArrayList<String>()
        var placed = false
        for (e in entries(raw, sep)) {
            if (keyOf(e, delim) == key) {
                if (!placed) { out += newEntry; placed = true }
            } else {
                out += e
            }
        }
        if (!placed) out += newEntry
        return out.joinToString(sep.toString())
    }

    /** Remove every entry for [key]; every other entry is kept unchanged. */
    fun remove(raw: String, sep: Char, delim: Char, key: String): String =
        entries(raw, sep).filter { keyOf(it, delim) != key }.joinToString(sep.toString())

    /**
     * Decode every entry with [decode], skipping (not failing on) the ones it rejects
     * by returning null or throwing. For READING only: never encode the result back
     * over the stored text; edit with [upsert] / [remove].
     */
    fun <T> decodeLenient(raw: String, sep: Char, decode: (String) -> Pair<String, T>?): LinkedHashMap<String, T> {
        val out = LinkedHashMap<String, T>()
        for (e in entries(raw, sep)) {
            val kv = runCatching { decode(e) }.getOrNull() ?: continue
            out[kv.first] = kv.second
        }
        return out
    }
}
