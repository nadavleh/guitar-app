package app.guitar.theory

/** One question of a running progression challenge, with the user's guesses per bar. */
data class ProgRunQuestion(
    val key: Int,
    val prog: Progression,
    /** The chords as heard (a "mix" question randomizes their types, so they are saved). */
    val resolved: List<ResolvedChord>,
    val guessDeg: List<Int?>,
    val guessExt: List<String?>,
    val guessLabel: List<String?>,
    val guessDom: List<Boolean>,
)

/** A progression challenge in progress. [missed] = questions already on the Drill list. */
data class ProgRun(
    val index: Int,
    val elapsedMs: Long,
    val answers: List<Boolean?>,
    val bars: List<Int>,
    val missed: Set<Int>,
    val questions: List<ProgRunQuestion>,
)

/** An interval challenge in progress. Its score is derived from [questions]. */
data class IntervalRun(val index: Int, val elapsedMs: Long, val questions: List<EarQuiz.IntervalQuestion>)

/** Any other challenge in progress. Its open question is not saved: restoring draws a new
 *  one, at [resumeIndex]. */
data class ScoreRun(val index: Int, val score: Int, val answered: Boolean, val elapsedMs: Long) {
    /** The question to continue on; [EarRunsCodec.TOTAL] = the last one was answered. */
    val resumeIndex: Int get() = if (answered) index + 1 else index
}

/** Every challenge in progress: null / absent = none of that kind is running. */
data class EarRuns(
    val progression: ProgRun? = null,
    val interval: IntervalRun? = null,
    /** Keyed by [EarRunsCodec.SCORE_KINDS]. */
    val scores: Map<String, ScoreRun> = emptyMap(),
)

/**
 * The saved form of the ear-training challenges in progress, so closing the app does not
 * put a half-done challenge back to question 1 with a score of 0. "key=value" lines
 * ([Kv]); a run that does not decode completely is dropped, never half-restored.
 *
 * Mirror: chorect-web/src/theory/earRuns.ts (same text, byte for byte).
 */
object EarRunsCodec {
    /** Questions per challenge, all kinds. */
    const val TOTAL = 10

    val SCORE_KINDS: List<String> = listOf("note2chord", "flavor", "advanced", "inversions", "augdim")

    private const val BARS = 4
    private const val NONE = "-"

    private fun optS(v: String?) = if (v == null) NONE else "+$v"
    private fun optI(v: Int?) = v?.toString() ?: NONE

    fun encode(r: EarRuns): String {
        val m = LinkedHashMap<String, String>()
        r.progression?.let { p ->
            m["prog"] = listOf(
                "${p.index}", "${p.elapsedMs}",
                p.answers.joinToString("") { if (it == null) NONE else Kv.b(it) },
                p.bars.joinToString(""),
                p.missed.sorted().joinToString(","),
            ).joinToString("\t")
            p.questions.forEachIndexed { i, q -> m["prog$i"] = encodeProgQuestion(q) }
        }
        r.interval?.let { v ->
            m["interval"] = "${v.index}\t${v.elapsedMs}"
            v.questions.forEachIndexed { i, q -> m["interval$i"] = encodeIntervalQuestion(q) }
        }
        for (k in SCORE_KINDS) r.scores[k]?.let { s ->
            m[k] = "${s.index}\t${s.score}\t${Kv.b(s.answered)}\t${s.elapsedMs}"
        }
        return Kv.encode(m)
    }

    fun decode(raw: String): EarRuns {
        val m = Kv.decode(raw)
        val scores = LinkedHashMap<String, ScoreRun>()
        for (k in SCORE_KINDS) m[k]?.let { decodeScore(it) }?.let { scores[k] = it }
        return EarRuns(decodeProg(m), decodeInterval(m), scores)
    }

    private fun encodeProgQuestion(q: ProgRunQuestion): String = listOf(
        "${q.key}", EarTraining.progressionKey(q.prog),
        q.resolved.joinToString("|") { "${it.symbol}^${it.romanLabel}^${it.root.value}" },
        q.guessDeg.joinToString("|") { optI(it) },
        q.guessExt.joinToString("|") { optS(it) },
        q.guessLabel.joinToString("|") { optS(it) },
        q.guessDom.joinToString("") { Kv.b(it) },
    ).joinToString("\t")

    private fun encodeIntervalQuestion(q: EarQuiz.IntervalQuestion): String = listOf(
        "${q.key.value}", q.questionMode.name, "${q.semitones}", Kv.b(q.ascending), optI(q.step), optI(q.guess),
        Kv.b(q.answered), Kv.b(q.missRecorded),
    ).joinToString("\t")

    private fun index(v: String?): Int? = Kv.int(v)?.takeIf { it in 0 until TOTAL }
    private fun elapsed(v: String?): Long? = Kv.int(v)?.takeIf { it >= 0 }?.toLong()

    /** Exactly [n] items, every one readable; else null. */
    private fun <T : Any> allOf(items: List<String>, n: Int, parse: (String) -> T?): List<T>? =
        items.mapNotNull(parse).takeIf { it.size == n && items.size == n }

    /** A wrapper, so "not answered" ([NONE]) and "unreadable" (null) stay apart. */
    private class Opt<T>(val v: T?)
    private fun optIntOf(s: String, range: IntRange): Opt<Int>? =
        if (s == NONE) Opt(null) else Kv.int(s)?.takeIf { it in range }?.let { Opt(it) }
    private fun optStrOf(s: String): Opt<String>? =
        if (s == NONE) Opt(null) else if (s.startsWith("+")) Opt(s.substring(1)) else null

    private fun flags(s: String, n: Int): List<Boolean>? = allOf(s.map { "$it" }, n) { Kv.bool(it) }

    private fun decodeScore(raw: String): ScoreRun? {
        val f = raw.split("\t")
        if (f.size != 4) return null
        val i = index(f[0]) ?: return null
        val answered = Kv.bool(f[2]) ?: return null
        val score = Kv.int(f[1])?.takeIf { it in 0..(i + if (answered) 1 else 0) } ?: return null
        return ScoreRun(i, score, answered, elapsed(f[3]) ?: return null)
    }

    private fun decodeProg(m: Map<String, String>): ProgRun? {
        val f = m["prog"]?.split("\t") ?: return null
        if (f.size != 5) return null
        val i = index(f[0]) ?: return null
        val ms = elapsed(f[1]) ?: return null
        val answers = allOf(f[2].map { "$it" }, TOTAL) { if (it == NONE) Opt(null) else Kv.bool(it)?.let { b -> Opt(b) } }
            ?: return null
        val bars = allOf(f[3].map { "$it" }, TOTAL) { c -> Kv.int(c)?.takeIf { it in 0..BARS } } ?: return null
        val missed = if (f[4].isEmpty()) emptyList() else f[4].split(",").let { l -> allOf(l, l.size) { index(it) } } ?: return null
        val qs = questions(m, "prog", i, ::decodeProgQuestion) ?: return null
        return ProgRun(i, ms, answers.map { it.v }, bars, missed.toSet(), qs)
    }

    private fun decodeInterval(m: Map<String, String>): IntervalRun? {
        val f = m["interval"]?.split("\t") ?: return null
        if (f.size != 2) return null
        val i = index(f[0]) ?: return null
        val ms = elapsed(f[1]) ?: return null
        return IntervalRun(i, ms, questions(m, "interval", i, ::decodeIntervalQuestion) ?: return null)
    }

    /** The "[prefix]0", "[prefix]1"… lines; null when one is unreadable or the current one
     *  (at [index]) is missing. */
    private fun <T : Any> questions(m: Map<String, String>, prefix: String, index: Int, parse: (String) -> T?): List<T>? {
        val out = ArrayList<T>()
        for (i in 0 until TOTAL) out.add(parse(m["$prefix$i"] ?: break) ?: return null)
        return out.takeIf { index < it.size }
    }

    private fun decodeProgQuestion(raw: String): ProgRunQuestion? {
        val f = raw.split("\t")
        if (f.size != 7) return null
        val key = Kv.int(f[0])?.takeIf { it in 0..11 } ?: return null
        val prog = EarTraining.progressionFromKey(f[1]) ?: return null
        val resolved = allOf(f[2].split("|"), BARS) { c ->
            val p = c.split("^")
            val root = Kv.int(p.getOrNull(2))?.takeIf { it in 0..11 }
            if (p.size != 3 || root == null || ChordLibrary.parse(p[0]) == null) null
            else ResolvedChord(p[0], p[1], PitchClass(root))
        } ?: return null
        val deg = allOf(f[3].split("|"), BARS) { optIntOf(it, 1..7) } ?: return null
        val ext = allOf(f[4].split("|"), BARS, ::optStrOf) ?: return null
        val label = allOf(f[5].split("|"), BARS, ::optStrOf) ?: return null
        val dom = flags(f[6], BARS) ?: return null
        return ProgRunQuestion(key, prog, resolved, deg.map { it.v }, ext.map { it.v }, label.map { it.v }, dom)
    }

    private fun decodeIntervalQuestion(raw: String): EarQuiz.IntervalQuestion? {
        val f = raw.split("\t")
        if (f.size != 8) return null
        val key = Kv.int(f[0])?.takeIf { it in 0..11 } ?: return null
        val mode = TrainingMode.entries.firstOrNull { it.name == f[1] } ?: return null
        val semis = Kv.int(f[2])?.takeIf { it in 0..12 } ?: return null
        val up = Kv.bool(f[3]) ?: return null
        val step = optIntOf(f[4], 0..12) ?: return null
        val guess = optIntOf(f[5], 0..12) ?: return null
        val answered = Kv.bool(f[6]) ?: return null
        val recorded = Kv.bool(f[7]) ?: return null
        return EarQuiz.IntervalQuestion(PitchClass(key), mode, semis, up, step.v, guess.v, answered, recorded)
    }
}
