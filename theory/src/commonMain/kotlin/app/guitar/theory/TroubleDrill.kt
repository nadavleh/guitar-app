package app.guitar.theory

import kotlin.random.Random

/**
 * One wrongly answered progression bar: the chord MOVE into it ([from] → [to], scale
 * degrees 1..7 of the question's mode) and the degree the user answered instead.
 * For bar 1 [from] is the last bar (the loop wraps around).
 */
data class BarConfusion(val major: Boolean, val from: Int, val to: Int, val guess: Int, val dateMillis: Long)

/** One progression of the trouble list: how strongly it trains the weak moves, and the
 *  weakest move it contains (its key, see [TroubleDrill.moveKey]). */
data class TroubleItem(val prog: Progression, val score: Int, val topMove: String)

/**
 * The trouble drill: which chord moves the user gets wrong, and a list of progressions
 * built around them. Three sources, integer-weighted so the web twin agrees exactly:
 *  - each wrong bar ([BarConfusion]) — the move into it: [CONFUSION_WEIGHT];
 *  - each saved missed progression — every move in it, times its miss count;
 *  - each saved interval miss — every diatonic move whose ROOT moves by that interval.
 * Candidates are the generator's own curated progressions (never synthesized ones), so
 * every drilled progression is a musical one.
 *
 * Mirror: chorect-web/src/theory/troubleDrill.ts.
 */
object TroubleDrill {
    /** Only the newest confusions are kept, so the stored string stays small. */
    const val MAX_KEPT = 500
    /** Progressions in the built list. */
    const val LIST_SIZE = 10
    const val CONFUSION_WEIGHT = 4
    const val MISSED_PROGRESSION_WEIGHT = 1
    const val INTERVAL_WEIGHT = 1

    private val MAJOR_SEMIS = listOf(0, 2, 4, 5, 7, 9, 11)
    private val MINOR_SEMIS = listOf(0, 2, 3, 5, 7, 8, 10)
    private val MAJOR_ROMAN = listOf("I", "ii", "iii", "IV", "V", "vi", "vii°")
    private val MINOR_ROMAN = listOf("i", "ii°", "bIII", "iv", "v", "bVI", "bVII")

    // ---- storage: "major(1/0),from,to,guess,dateMillis" rows joined by ';' ----

    fun encode(list: List<BarConfusion>): String =
        list.joinToString(";") { "${if (it.major) 1 else 0},${it.from},${it.to},${it.guess},${it.dateMillis}" }

    fun decode(raw: String): List<BarConfusion> = raw.split(";").mapNotNull { row ->
        val f = row.split(",")
        if (f.size != 5) return@mapNotNull null
        val major = when (f[0]) { "1" -> true; "0" -> false; else -> return@mapNotNull null }
        val from = Kv.int(f[1])?.takeIf { it in 1..7 } ?: return@mapNotNull null
        val to = Kv.int(f[2])?.takeIf { it in 1..7 } ?: return@mapNotNull null
        val guess = Kv.int(f[3])?.takeIf { it in 1..7 } ?: return@mapNotNull null
        val date = f[4].toLongOrNull()?.takeIf { it >= 0 && f[4].all { c -> c.isDigit() } } ?: return@mapNotNull null
        BarConfusion(major, from, to, guess, date)
    }

    /** [list] plus [c], keeping only the newest [MAX_KEPT]. */
    fun append(list: List<BarConfusion>, c: BarConfusion): List<BarConfusion> = (list + c).takeLast(MAX_KEPT)

    /** The confusions of one answered question: every bar whose degree guess is wrong. */
    fun confusionsOf(prog: Progression, guesses: List<Int?>, dateMillis: Long): List<BarConfusion> =
        prog.degrees.indices.mapNotNull { i ->
            val g = guesses.getOrNull(i) ?: return@mapNotNull null
            val to = prog.degrees[i]
            if (g == to) null
            else BarConfusion(prog.mode == TrainingMode.Major, prog.degrees[(i + prog.degrees.size - 1) % prog.degrees.size], to, g, dateMillis)
        }

    // ---- moves ----

    fun moveKey(major: Boolean, from: Int, to: Int): String = "${if (major) "maj" else "min"}:$from>$to"

    /** "I → vi" for a [moveKey]. */
    fun moveLabel(key: String): String {
        val m = Regex("^(maj|min):([1-7])>([1-7])$").matchEntire(key) ?: return key
        val roman = if (m.groupValues[1] == "maj") MAJOR_ROMAN else MINOR_ROMAN
        return roman[m.groupValues[2].toInt() - 1] + " → " + roman[m.groupValues[3].toInt() - 1]
    }

    /** The moves a looped progression plays, the wrap-around last → first included;
     *  a chord repeated in place is no move. */
    fun moves(p: Progression): List<String> {
        val d = p.degrees
        return d.indices.mapNotNull { i ->
            val from = d[i]
            val to = d[(i + 1) % d.size]
            if (from == to) null else moveKey(p.mode == TrainingMode.Major, from, to)
        }
    }

    /** Semitones the root rises from degree [from] to [to] (0..11). */
    private fun rootMotion(major: Boolean, from: Int, to: Int): Int {
        val s = if (major) MAJOR_SEMIS else MINOR_SEMIS
        return ((s[to - 1] - s[from - 1]) % 12 + 12) % 12
    }

    /** Weight per move key; keys appear in the order their first evidence was met. */
    fun moveWeights(
        confusions: List<BarConfusion>,
        missedProgressions: Map<String, Int>,
        intervalMisses: List<IntervalMiss>,
    ): Map<String, Int> {
        val w = LinkedHashMap<String, Int>()
        fun add(k: String, v: Int) { w[k] = (w[k] ?: 0) + v }
        for (c in confusions) if (c.from != c.to) add(moveKey(c.major, c.from, c.to), CONFUSION_WEIGHT)
        for ((k, count) in missedProgressions) {
            val p = EarTraining.progressionFromKey(k) ?: continue
            if (count <= 0) continue
            for (m in moves(p)) add(m, MISSED_PROGRESSION_WEIGHT * count)
        }
        for (miss in intervalMisses) {
            val up = ((if (miss.ascending) miss.asked else -miss.asked) % 12 + 12) % 12
            if (up == 0) continue
            for (major in listOf(true, false)) for (from in 1..7) for (to in 1..7) {
                if (from != to && rootMotion(major, from, to) == up) add(moveKey(major, from, to), INTERVAL_WEIGHT)
            }
        }
        return w
    }

    /** The curated progressions the drill may use, deduplicated, honouring the mode flags. */
    fun candidates(includeMajor: Boolean, includeMinor: Boolean): List<Progression> {
        val all = EarTraining.MAJOR_PROGRESSIONS + EarTraining.MINOR_PROGRESSIONS +
            EarTraining.MINOR_HARMONIC_PROGRESSIONS + EarTraining.III_FOCUS_PROGRESSIONS +
            EarTraining.THIRD_SIXTH_DRILL_PROGRESSIONS + EarTraining.THIRD_SIXTH_CONTRAST_DRILL
        val seen = HashSet<String>()
        return all.filter { p ->
            val ok = if (p.mode == TrainingMode.Major) includeMajor else includeMinor
            ok && seen.add(EarTraining.progressionKey(p))
        }
    }

    /** The [size] candidates that train the weak moves most (score = sum of their moves'
     *  weights; ties keep candidate order). Empty when nothing is known yet. */
    fun build(weights: Map<String, Int>, candidates: List<Progression>, size: Int = LIST_SIZE): List<TroubleItem> =
        candidates.mapNotNull { p ->
            val ms = moves(p)
            val score = ms.sumOf { weights[it] ?: 0 }
            if (score <= 0) return@mapNotNull null
            // The heaviest move; first one on ties.
            var top = ms.first()
            for (m in ms) if ((weights[m] ?: 0) > (weights[top] ?: 0)) top = m
            TroubleItem(p, score, top)
        }.sortedByDescending { it.score }.take(size)

    /** Weighted draw from [items] by score, not repeating [lastKey] when there is a choice. */
    fun pick(items: List<TroubleItem>, lastKey: String?, rng: Random): TroubleItem? {
        if (items.isEmpty()) return null
        val usable = if (items.size >= 2) items.filter { EarTraining.progressionKey(it.prog) != lastKey } else items
        var r = rng.nextInt(usable.sumOf { it.score })
        for (e in usable) { if (r < e.score) return e; r -= e.score }
        return usable.last()
    }
}
