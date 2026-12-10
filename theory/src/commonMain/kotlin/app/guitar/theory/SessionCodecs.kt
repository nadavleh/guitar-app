package app.guitar.theory

/**
 * The "key=value" line format every screen's saved SESSION part uses (see the app's
 * Session.kt), plus the pure session codecs of the drum looper, the block player and the
 * cavaquinho progression looper — lifted out of their state classes so restore rules
 * (validation, clamping) are unit-testable and identical on both platforms (review G1).
 *
 * Each `decode` returns a patch: a field is null when its line is missing or invalid, and
 * the state then keeps its current value.
 *
 * Mirror: chorect-web/src/theory/sessionCodecs.ts.
 */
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

    /** Strict decimal integer ("-?digits"), like the web twin's Kv.int. */
    fun int(v: String?): Int? = if (v != null && STRICT_INT.matches(v)) v.toIntOrNull() else null
    private val STRICT_INT = Regex("^-?\\d+$")
}

/** The drum looper's saved session: the beat on screen and its feel. [beat] is the
 *  encoded SavedBeat; [lockLandscape] is Android-only (null = not saved). */
data class SambaSession(
    val beat: String,
    val name: String?,
    val bpm: Int,
    val swing: Int,
    val swingModel: SwingModel,
    val metronome: Boolean,
    val lockLandscape: Boolean?,
    val trackModels: Map<String, SwingModel>,
)

data class SambaSessionPatch(
    val beat: String?,
    /** The raw "name" line: null = no line (keep), "" = no name loaded. */
    val name: String?,
    val bpm: Int?,
    val swing: Int?,
    val swingModel: SwingModel?,
    val metronome: Boolean?,
    val lockLandscape: Boolean?,
    /** Null = no line (keep); otherwise REPLACES the per-track models. */
    val trackModels: Map<String, SwingModel>?,
)

object SambaSessionCodec {
    const val BPM_MIN = 10
    const val BPM_MAX = 300

    fun encode(s: SambaSession): String {
        val m = linkedMapOf(
            "beat" to s.beat, "name" to (s.name ?: ""), "bpm" to "${s.bpm}", "swing" to "${s.swing}",
            "swingModel" to s.swingModel.name, "metro" to Kv.b(s.metronome),
        )
        s.lockLandscape?.let { m["land"] = Kv.b(it) }
        m["trackModels"] = s.trackModels.entries.joinToString(",") { "${it.key}:${it.value.name}" }
        return Kv.encode(m)
    }

    fun decode(raw: String): SambaSessionPatch {
        val m = Kv.decode(raw)
        val models = SwingModel.entries.toTypedArray()
        val trackModels = m["trackModels"]?.let { tm ->
            val out = LinkedHashMap<String, SwingModel>()
            for (e in tm.split(",")) {
                val i = e.indexOf(':')
                if (i <= 0) continue
                Kv.enumOf(e.substring(i + 1), models)?.let { out[e.substring(0, i)] = it }
            }
            out
        }
        return SambaSessionPatch(
            beat = m["beat"],
            name = m["name"],
            bpm = Kv.int(m["bpm"])?.coerceIn(BPM_MIN, BPM_MAX),
            swing = Kv.int(m["swing"])?.coerceIn(0, 100),
            swingModel = Kv.enumOf(m["swingModel"], models),
            metronome = Kv.bool(m["metro"]),
            lockLandscape = Kv.bool(m["land"]),
            trackModels = trackModels,
        )
    }
}

/** The block player's saved session. */
data class BlocksSession(val bpm: Int, val metronome: Boolean, val countIn: Boolean)

data class BlocksSessionPatch(val bpm: Int?, val metronome: Boolean?, val countIn: Boolean?)

object BlocksSessionCodec {
    const val BPM_MIN = 10
    const val BPM_MAX = 300

    fun encode(s: BlocksSession): String =
        Kv.encode(linkedMapOf("bpm" to "${s.bpm}", "metro" to Kv.b(s.metronome), "countIn" to Kv.b(s.countIn)))

    fun decode(raw: String): BlocksSessionPatch {
        val m = Kv.decode(raw)
        return BlocksSessionPatch(
            bpm = Kv.int(m["bpm"])?.coerceIn(BPM_MIN, BPM_MAX),
            metronome = Kv.bool(m["metro"]),
            countIn = Kv.bool(m["countIn"]),
        )
    }
}

/** The cavaquinho progression looper's saved session. */
data class CavaqProgSession(
    val sequenceId: String, val key: Int, val transpose: Int, val bpm: Int,
    val position: Int, val formRoot: Int, val formQuality: String,
)

/** [position] is NOT clamped here: its range depends on the restored sequence and key,
 *  so the state clamps it to its position count after applying the rest. */
data class CavaqProgSessionPatch(
    val sequenceId: String?, val key: Int?, val transpose: Int?, val bpm: Int?,
    val position: Int?, val formRoot: Int?, val formQuality: String?,
)

object CavaqProgSessionCodec {
    const val BPM_MIN = 30
    const val BPM_MAX = 240

    fun encode(s: CavaqProgSession): String = Kv.encode(linkedMapOf(
        "seq" to s.sequenceId, "key" to "${s.key}", "transpose" to "${s.transpose}", "bpm" to "${s.bpm}",
        "pos" to "${s.position}", "formRoot" to "${s.formRoot}", "formQ" to s.formQuality,
    ))

    fun decode(raw: String): CavaqProgSessionPatch {
        val m = Kv.decode(raw)
        return CavaqProgSessionPatch(
            sequenceId = m["seq"]?.takeIf { CavaqSequences.byId(it) != null },
            key = Kv.int(m["key"])?.takeIf { it in 0..11 },
            transpose = Kv.int(m["transpose"]),
            bpm = Kv.int(m["bpm"])?.coerceIn(BPM_MIN, BPM_MAX),
            position = Kv.int(m["pos"]),
            formRoot = Kv.int(m["formRoot"])?.takeIf { it in 0..11 },
            formQuality = m["formQ"]?.takeIf { it.isEmpty() || ChordLibrary.qualities.containsKey(it) },
        )
    }

    /** A restored position, clamped to the [count] positions the sequence offers. */
    fun clampPosition(position: Int, count: Int): Int = position.coerceIn(0, maxOf(count, 1) - 1)
}
