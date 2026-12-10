package app.guitar.theory

/**
 * One versioned JSON file holding ALL of a user's data (review finding E7): saved beats,
 * drum blocks, user phrases, custom tunings, challenge scores, the progression drill list
 * and its takes, interval misses, mixer levels and settings.
 *
 *     { "format": "chorect-user-data", "version": 1, "exportedAt": "...", "app": "...",
 *       "data": { "settings": {...}, "customTunings": {...}, ... } }
 *
 * The file is the SAME on both platforms (web twin: chorect-web/src/theory/userData.ts),
 * so an export from one imports on the other. Each section carries the canonical
 * cross-platform form of its entries:
 *  - savedBeats: name -> [SavedBeat.encode] (the same string on both platforms)
 *  - drumBlocks: name -> DrumBlock.encode ("name=..."), userPhrases: label -> encodePresetTrack
 *  - customTunings: name -> MIDI numbers of the open strings, low string first
 *  - drumVolumes: mixer key -> 0..1; challengeScores: rows {score,total,durationMs,dateMillis,kind}
 *  - progressionMistakes: key -> count; progressionMistakeTakes: key -> MissedTake encoding
 *  - intervalMisses: the [IntervalMisses.encode] string
 *  - settings: {instrument, tuning, labelMode, leftHanded, themeMode (dark|light|auto),
 *    haptics, reduceMotion,
 *    accent (lowercase), tabOrder [..], voicingShell, a4Hz, ringSustainMs, strumMs,
 *    tapOnTouchDown, guitarVolumePct, cavaquinhoVolumePct, sound, eq {Sound: {bass,mid,treble}},
 *    reverb {Sound: 0..1}, chordSlots [..]}, carried as raw JSON and read by each app.
 *
 * Nothing is ever dropped: an entry this build cannot read is KEPT raw (in [UserData.kept])
 * and written back by [encode], but not imported. Unknown keys (a newer build's sections,
 * settings or top-level fields) are carried the same way. A file of a newer [VERSION] is
 * rejected with a clear message. [encode] of a decoded file reproduces it byte for byte
 * when it is in canonical form (the shared fixture tools/fixtures/user-data-v1.json is).
 */
object UserDataBundle {
    const val FORMAT = "chorect-user-data"
    const val VERSION = 1

    /** The data sections, in file order. */
    val SECTIONS = listOf(
        "settings", "customTunings", "savedBeats", "drumBlocks", "userPhrases", "drumVolumes",
        "challengeScores", "progressionMistakes", "progressionMistakeTakes", "intervalMisses",
    )

    /** One challenge result, in its canonical (cross-platform) form. */
    data class ScoreRow(val score: Int, val total: Int, val durationMs: Long, val dateMillis: Long, val kind: String = "progression")

    data class UserData(
        val exportedAt: String = "",
        val app: String = "",
        val settings: Map<String, Any?> = emptyMap(),
        val customTunings: Map<String, List<Int>> = emptyMap(),
        val savedBeats: Map<String, String> = emptyMap(),
        val drumBlocks: Map<String, String> = emptyMap(),
        val userPhrases: Map<String, String> = emptyMap(),
        val drumVolumes: Map<String, Double> = emptyMap(),
        val challengeScores: List<ScoreRow> = emptyList(),
        val progressionMistakes: Map<String, Int> = emptyMap(),
        val progressionMistakeTakes: Map<String, String> = emptyMap(),
        val intervalMisses: String = "",
        /** Map-section entries this build could not read, raw, by section: carried, not imported. */
        val kept: Map<String, Map<String, Any?>> = emptyMap(),
        /** challengeScores rows this build could not read, raw. */
        val keptScores: List<Any?> = emptyList(),
        /** Unknown data sections (a newer build's), raw. */
        val extraData: Map<String, Any?> = emptyMap(),
        /** Unknown top-level fields, raw. */
        val extra: Map<String, Any?> = emptyMap(),
    ) {
        /** Entries the file holds that this build will not import. */
        val skipped: Int get() = kept.values.sumOf { it.size } + keptScores.size
    }

    sealed class Decoded {
        data class Ok(val data: UserData) : Decoded()
        data class Error(val message: String) : Decoded()
    }

    // ---------- validation of single entries (shared rules with the web twin) ----------

    private fun noneOf(s: String, chars: String) = s.none { it in chars }

    private fun tuningOf(k: String, v: Any?): List<Int>? {
        if (k.isBlank() || !noneOf(k, "|;")) return null
        val l = v as? List<*> ?: return null
        if (l.isEmpty() || l.size > 12) return null
        return l.map { n -> wholeOf(n)?.takeIf { it in 0..127 }?.toInt() ?: return null }
    }

    private fun beatOf(k: String, v: Any?): String? {
        if (k.isEmpty() || k.trim() != k || !noneOf(k, "=;|,~\n\r")) return null
        val s = v as? String ?: return null
        return s.takeIf { it.isNotEmpty() && noneOf(it, "\n\r") }
    }

    /** Blocks and phrases: the value embeds its own name ("name=..."). */
    private fun namedLineOf(k: String, v: Any?): String? {
        if (k.isEmpty() || !noneOf(k, "=\n\r")) return null
        val s = v as? String ?: return null
        return s.takeIf { it.startsWith("$k=") && noneOf(it, "\n\r") }
    }

    private fun plainKey(k: String) = k.isNotEmpty() && noneOf(k, "=;\n\r")

    private fun volumeOf(k: String, v: Any?): Double? =
        if (!plainKey(k)) null else (v as? Double)?.takeIf { it in 0.0..1.0 }

    private fun mistakeOf(k: String, v: Any?): Int? =
        if (!plainKey(k)) null else wholeOf(v)?.takeIf { it in 1..1_000_000 }?.toInt()

    private fun takeOf(k: String, v: Any?): String? =
        if (!plainKey(k)) null else (v as? String)?.takeIf { it.isNotEmpty() && noneOf(it, "=;\n\r") }

    private fun scoreOf(v: Any?): ScoreRow? {
        val m = v as? Map<*, *> ?: return null
        val score = wholeOf(m["score"]) ?: return null
        val total = wholeOf(m["total"]) ?: return null
        val dur = wholeOf(m["durationMs"]) ?: return null
        val date = wholeOf(m["dateMillis"]) ?: return null
        val kind = when (val k = m["kind"]) { null -> "progression"; is String -> k; else -> return null }
        if (score !in 0..100_000 || total !in 0..100_000 || kind.isEmpty() || !noneOf(kind, ",;")) return null
        return ScoreRow(score.toInt(), total.toInt(), dur, date, kind)
    }

    /** A JSON number that is a whole number (as Long), else null. */
    private fun wholeOf(v: Any?): Long? {
        val d = v as? Double ?: return null
        return if (d.isFinite() && d == Math.floor(d) && Math.abs(d) < 9.0e15) d.toLong() else null
    }

    // ---------- decode / encode ----------

    fun decode(text: String): Decoded {
        val root = try { MiniJson.parse(text) } catch (e: IllegalArgumentException) {
            return Decoded.Error("Not a Chorect data file (not valid JSON).")
        }
        if (root !is Map<*, *> || root["format"] != FORMAT) return Decoded.Error("Not a Chorect data file.")
        val version = wholeOf(root["version"]) ?: return Decoded.Error("Not a Chorect data file (no version).")
        if (version > VERSION) return Decoded.Error(
            "This file was made by a newer version of Chorect (data format $version). Update the app to import it.")
        if (version < 1) return Decoded.Error("Not a Chorect data file (bad version).")
        val data = root["data"] as? Map<*, *> ?: return Decoded.Error("Not a Chorect data file (no data).")
        for (s in SECTIONS) {
            val v = data[s] ?: continue
            val ok = when (s) {
                "challengeScores" -> v is List<*>
                "intervalMisses" -> v is String
                else -> v is Map<*, *>
            }
            if (!ok) return Decoded.Error("Not a Chorect data file (section \"$s\" is malformed).")
        }
        val kept = LinkedHashMap<String, Map<String, Any?>>()
        fun <T> section(name: String, read: (String, Any?) -> T?): Map<String, T> {
            val out = LinkedHashMap<String, T>()
            val bad = LinkedHashMap<String, Any?>()
            (data[name] as? Map<*, *>)?.forEach { (k, v) ->
                val t = read(k as String, v)
                if (t == null) bad[k] = v else out[k] = t
            }
            if (bad.isNotEmpty()) kept[name] = bad
            return out
        }
        val customTunings = section("customTunings", ::tuningOf)
        val savedBeats = section("savedBeats", ::beatOf)
        val drumBlocks = section("drumBlocks", ::namedLineOf)
        val userPhrases = section("userPhrases", ::namedLineOf)
        val drumVolumes = section("drumVolumes", ::volumeOf)
        val scores = ArrayList<ScoreRow>()
        val keptScores = ArrayList<Any?>()
        (data["challengeScores"] as? List<*>)?.forEach { r -> scoreOf(r)?.let { scores += it } ?: keptScores.add(r) }
        val mistakes = section("progressionMistakes", ::mistakeOf)
        val takes = section("progressionMistakeTakes", ::takeOf)
        @Suppress("UNCHECKED_CAST")
        return Decoded.Ok(UserData(
            exportedAt = root["exportedAt"] as? String ?: "",
            app = root["app"] as? String ?: "",
            settings = (data["settings"] as? Map<String, Any?>) ?: emptyMap(),
            customTunings = customTunings,
            savedBeats = savedBeats,
            drumBlocks = drumBlocks,
            userPhrases = userPhrases,
            drumVolumes = drumVolumes,
            challengeScores = scores,
            progressionMistakes = mistakes,
            progressionMistakeTakes = takes,
            intervalMisses = data["intervalMisses"] as? String ?: "",
            kept = kept,
            keptScores = keptScores,
            extraData = data.entries.filter { it.key !in SECTIONS }.associate { it.key as String to it.value },
            extra = root.entries.filter { it.key !in TOP_KEYS }.associate { it.key as String to it.value },
        ))
    }

    private val TOP_KEYS = setOf("format", "version", "exportedAt", "app", "data")

    /** Pretty-printed JSON, byte-identical to the web twin's JSON.stringify(x, null, 2). */
    fun encode(d: UserData): String {
        fun <T> withKept(name: String, m: Map<String, T>, conv: (T) -> Any?): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            for ((k, v) in m) out[k] = conv(v)
            d.kept[name]?.forEach { (k, v) -> if (k !in out) out[k] = v }
            return out
        }
        val data = LinkedHashMap<String, Any?>()
        data["settings"] = d.settings
        data["customTunings"] = withKept("customTunings", d.customTunings) { l -> l.map { it.toDouble() } }
        data["savedBeats"] = withKept("savedBeats", d.savedBeats) { it }
        data["drumBlocks"] = withKept("drumBlocks", d.drumBlocks) { it }
        data["userPhrases"] = withKept("userPhrases", d.userPhrases) { it }
        data["drumVolumes"] = withKept("drumVolumes", d.drumVolumes) { it }
        data["challengeScores"] = d.challengeScores.map { r ->
            linkedMapOf<String, Any?>("score" to r.score.toDouble(), "total" to r.total.toDouble(),
                "durationMs" to r.durationMs.toDouble(), "dateMillis" to r.dateMillis.toDouble(), "kind" to r.kind)
        } + d.keptScores
        data["progressionMistakes"] = withKept("progressionMistakes", d.progressionMistakes) { it.toDouble() }
        data["progressionMistakeTakes"] = withKept("progressionMistakeTakes", d.progressionMistakeTakes) { it }
        data["intervalMisses"] = d.intervalMisses
        for ((k, v) in d.extraData) if (k !in data) data[k] = v
        val root = LinkedHashMap<String, Any?>()
        root["format"] = FORMAT
        root["version"] = VERSION.toDouble()
        root["exportedAt"] = d.exportedAt
        root["app"] = d.app
        root["data"] = data
        for ((k, v) in d.extra) if (k !in root) root[k] = v
        return MiniJson.write(root)
    }

    // ---------- summary + merge helpers (shared with the web twin) ----------

    private fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"

    /** "2 beats, 1 tuning, settings imported (1 unreadable entry skipped)". */
    fun summary(d: UserData): String {
        val parts = ArrayList<String>()
        fun add(n: Int, one: String, many: String) { if (n > 0) parts += count(n, one, many) }
        add(d.savedBeats.size, "beat", "beats")
        add(d.drumBlocks.size, "block", "blocks")
        add(d.userPhrases.size, "phrase", "phrases")
        add(d.customTunings.size, "tuning", "tunings")
        add(d.challengeScores.size, "score", "scores")
        add(d.progressionMistakes.size, "drill item", "drill items")
        add(d.progressionMistakeTakes.size, "drill take", "drill takes")
        add(IntervalMisses.decode(d.intervalMisses).size, "interval miss", "interval misses")
        add(d.drumVolumes.size, "mixer level", "mixer levels")
        if (d.settings.isNotEmpty()) parts += "settings"
        var s = if (parts.isEmpty()) "Nothing imported" else parts.joinToString(", ") + " imported"
        if (d.skipped > 0) s += " (${count(d.skipped, "unreadable entry", "unreadable entries")} skipped)"
        return s
    }

    /** Scores merged: exact duplicates once, then the best [maxPerKind] of each kind
     *  (score desc, time asc), kinds in order of first appearance. */
    fun mergeScores(existing: List<ScoreRow>, incoming: List<ScoreRow>, maxPerKind: Int = 10): List<ScoreRow> {
        val all = LinkedHashSet<ScoreRow>().apply { addAll(existing); addAll(incoming) }
        return all.groupBy { it.kind }.values.flatMap { rows ->
            rows.sortedWith(compareByDescending<ScoreRow> { it.score }.thenBy { it.durationMs }).take(maxPerKind)
        }
    }

    /** Interval misses merged: rows not already held are added, all ordered by date (stable),
     *  trimmed to the newest [IntervalMisses.MAX_KEPT]. */
    fun mergeIntervalMisses(existing: String, incoming: String): String {
        val all = LinkedHashSet<IntervalMiss>().apply {
            addAll(IntervalMisses.decode(existing)); addAll(IntervalMisses.decode(incoming))
        }
        return IntervalMisses.encode(all.sortedBy { it.dateMillis }.takeLast(IntervalMisses.MAX_KEPT))
    }

    /** "chorect-data-2026-12-10.json" for an ISO date "2026-12-10...". */
    fun fileName(isoDate: String): String = "chorect-data-${isoDate.take(10)}.json"
}

/**
 * Minimal JSON reader/writer for [UserDataBundle]. Values: Map (LinkedHashMap, key order
 * kept), List, String, Double (every number), Boolean, null. [write] matches JavaScript's
 * JSON.stringify(value, null, 2) for these values, so both platforms write the same bytes.
 */
object MiniJson {
    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val v = p.value()
        p.ws()
        require(p.i == text.length) { "trailing text at ${p.i}" }
        return v
    }

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i] in " \t\r\n") i++ }
        fun fail(): Nothing = throw IllegalArgumentException("bad JSON at $i")
        fun value(): Any? {
            if (i >= s.length) fail()
            return when (s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> num()
            }
        }
        fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) fail()
            i += word.length
            return v
        }
        fun obj(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            i++; ws()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail()
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') fail()
                i++; ws()
                out[k] = value()
                ws()
                if (i >= s.length) fail()
                when (s[i]) { ',' -> i++; '}' -> { i++; return out }; else -> fail() }
            }
        }
        fun arr(): List<Any?> {
            val out = ArrayList<Any?>()
            i++; ws()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                ws()
                out += value()
                ws()
                if (i >= s.length) fail()
                when (s[i]) { ',' -> i++; ']' -> { i++; return out }; else -> fail() }
            }
        }
        fun str(): String {
            val sb = StringBuilder()
            i++
            while (true) {
                if (i >= s.length) fail()
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail()
                        when (val e = s[i++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                            'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail()
                                sb.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail())
                                i += 4
                            }
                            else -> { i--; fail() }
                        }
                    }
                    c < ' ' -> fail()
                    else -> sb.append(c)
                }
            }
        }
        fun num(): Double {
            val m = NUM.find(s, i)?.takeIf { it.range.first == i } ?: fail()
            i = m.range.last + 1
            return m.value.toDouble()
        }
    }

    private val NUM = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    fun write(v: Any?): String = StringBuilder().also { write(v, "", it) }.toString()

    private fun write(v: Any?, ind: String, sb: StringBuilder) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(v.toString())
            is String -> quote(v, sb)
            is Number -> sb.append(number(v.toDouble()))
            is Map<*, *> -> {
                if (v.isEmpty()) { sb.append("{}"); return }
                val inner = "$ind  "
                sb.append("{\n")
                var first = true
                for ((k, x) in v) {
                    if (!first) sb.append(",\n")
                    first = false
                    sb.append(inner); quote(k.toString(), sb); sb.append(": "); write(x, inner, sb)
                }
                sb.append('\n').append(ind).append('}')
            }
            is List<*> -> {
                if (v.isEmpty()) { sb.append("[]"); return }
                val inner = "$ind  "
                sb.append("[\n")
                v.forEachIndexed { n, x ->
                    if (n > 0) sb.append(",\n")
                    sb.append(inner); write(x, inner, sb)
                }
                sb.append('\n').append(ind).append(']')
            }
            else -> quote(v.toString(), sb)
        }
    }

    /** A number the way JavaScript prints it, for the values user data holds: whole numbers
     *  without ".0", fractions in plain decimal (both platforms print the shortest form). */
    private fun number(d: Double): String {
        if (!d.isFinite()) return "null"
        if (d == Math.floor(d) && Math.abs(d) < 1e15) return if (d == 0.0) "0" else d.toLong().toString()
        val plain = java.math.BigDecimal(d.toString()).stripTrailingZeros().toPlainString()
        return if (Math.abs(d) >= 1e-6) plain else d.toString().replace("E", "e")
    }

    private fun quote(s: String, sb: StringBuilder) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\""); '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n"); '\r' -> sb.append("\\r"); '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b"); '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        sb.append('"')
    }
}
