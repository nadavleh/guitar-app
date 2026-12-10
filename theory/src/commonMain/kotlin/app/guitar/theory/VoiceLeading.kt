package app.guitar.theory

import kotlin.math.abs

/**
 * Pick chord voicings in a progression so they minimize finger movement — the way a
 * human player naturally chooses voicings that flow smoothly into each other.
 *
 * The metric ([movementCost]) is the sum over all strings of the per-string fret
 * displacement, a small fixed penalty when one shape mutes a string the other plays,
 * and a smaller fixed cost when one side is an OPEN string (lifting or placing a finger
 * there is not a slide along the neck, so 0 → 9 is not 9 frets of travel).
 * Lower cost = smoother transition.
 *
 * [bestPath] chooses the voicings of a WHOLE progression at once (Viterbi over the
 * candidate shapes of every bar), so an early cheap move can no longer force an
 * expensive one later; a loop also pays its last → first wrap-around. [pickMinMovement]
 * is the greedy one-step choice, kept for live single-chord callers.
 *
 * Example: starting from G major in the E-shape barre (3 5 5 4 3 3), picking C major
 * by min-movement chooses the A-shape barre (x 3 5 5 5 3), cost 8, over the open-C
 * C-shape (x 3 2 0 1 0), cost 14, or the E-shape barred for C (8 10 10 9 8 8), cost 30.
 */
object VoiceLeading {

    /** What a string costs when one side is open (fret 0) and the other fretted: a
     *  finger lifts or lands without sliding, but the hand still changes position, so it
     *  is not free. 2 keeps the barre round trip x35553 / 355433 (Nadav's example)
     *  ahead of dropping to open G. */
    const val OPEN_STRING_COST = 2

    /** How much more movement a repeated chord's earlier grip may cost than the smoothest
     *  path and still be kept (a chord that comes back keeps its grip unless voice leading
     *  clearly wants another — Nadav, 2026-12-08). Changing grip costs this + 0.5, so a
     *  tie keeps the old grip. */
    const val REPEAT_GRIP_SLACK = 2

    /** Sum of per-string fret displacement, plus [mutePenalty] for each muted ↔ played
     *  string and [openCost] for each open ↔ fretted string. */
    fun movementCost(
        prev: ChordShape, next: ChordShape,
        mutePenalty: Int = 3, openCost: Int = OPEN_STRING_COST,
    ): Int {
        require(mutePenalty >= 0 && openCost >= 0)
        val n = minOf(prev.frets.size, next.frets.size)
        var cost = 0
        for (s in 0 until n) {
            val a = prev.frets[s]
            val b = next.frets[s]
            cost += when {
                a == null && b == null -> 0
                a == null || b == null -> mutePenalty
                a == b -> 0
                // Open ↔ fretted: a fixed small cost, never more than the plain distance.
                a == 0 || b == 0 -> minOf(openCost, abs(a - b))
                else -> abs(a - b)
            }
        }
        return cost
    }

    /** Index into [candidates] of the voicing closest to [prev] by [movementCost].
     *  Returns 0 if [candidates] is empty (shouldn't happen for callers but safe). */
    fun pickMinMovement(prev: ChordShape, candidates: List<ChordShape>): Int {
        if (candidates.isEmpty()) return 0
        var best = 0
        var bestCost = movementCost(prev, candidates[0])
        for (i in 1 until candidates.size) {
            val c = movementCost(prev, candidates[i])
            if (c < bestCost) {
                bestCost = c
                best = i
            }
        }
        return best
    }

    /** Total [movementCost] of a chosen path; bars with no shape (null) are skipped, the
     *  movement carries across them. A [loop] also pays the last → first wrap-around. */
    fun pathCost(path: List<ChordShape?>, loop: Boolean = false): Int {
        val ps = path.filterNotNull()
        var c = 0
        for (i in 1 until ps.size) c += movementCost(ps[i - 1], ps[i])
        if (loop && ps.size > 1) c += movementCost(ps.last(), ps.first())
        return c
    }

    /**
     * Least-total-movement voicing for every bar of a progression (Viterbi).
     *
     * @param candidates per bar, the voicings to choose from; an empty list = no
     *   playable voicing (result null, movement carries across it).
     * @param loop the progression repeats, so the last → first move is charged too.
     * @param fixedFirst forces the FIRST non-empty bar to this candidate index (a
     *   position chosen by the user, or a preferred starting shape).
     * @param keys chord identity per bar (e.g. the symbol). A chord that comes back keeps
     *   the grip it had the first time unless that costs more than [REPEAT_GRIP_SLACK]
     *   extra movement. Null = no repeat rule.
     * @return the chosen candidate index per bar (null for empty bars).
     */
    fun bestPath(
        candidates: List<List<ChordShape>>,
        loop: Boolean = false,
        fixedFirst: Int? = null,
        keys: List<String>? = null,
    ): List<Int?> {
        require(keys == null || keys.size == candidates.size)
        val bars = candidates.indices.filter { candidates[it].isNotEmpty() }
        val out = MutableList<Int?>(candidates.size) { null }
        if (bars.isEmpty()) return out
        var path = viterbi(candidates, bars, loop, fixedFirst, null)
        if (keys != null) {
            // The repeat rule is not Markov (it ties a bar to an earlier one), so iterate:
            // penalise leaving the grip each chord had at its first occurrence on the
            // current path, re-solve, and stop when the path is stable.
            var iter = 0
            while (iter++ < 4) {
                val ref = HashMap<String, List<Int?>>()
                val penalty = Array(bars.size) { k ->
                    val bar = bars[k]
                    val first = ref[keys[bar]]
                    if (first == null) {
                        ref[keys[bar]] = candidates[bar][path[k]].frets
                        null
                    } else DoubleArray(candidates[bar].size) { c ->
                        if (candidates[bar][c].frets == first) 0.0 else REPEAT_GRIP_SLACK + 0.5
                    }
                }
                val next = viterbi(candidates, bars, loop, fixedFirst, penalty)
                if (next.contentEquals(path)) break
                path = next
            }
        }
        for (k in bars.indices) out[bars[k]] = path[k]
        return out
    }

    /** Shortest path through the non-empty [bars]; [unary] adds a per-candidate cost. */
    private fun viterbi(
        candidates: List<List<ChordShape>>,
        bars: List<Int>,
        loop: Boolean,
        fixedFirst: Int?,
        unary: Array<DoubleArray?>?,
    ): IntArray {
        val m = bars.size
        val firstCands = candidates[bars[0]]
        val starts: List<Int> = if (fixedFirst != null) listOf(fixedFirst.coerceIn(0, firstCands.size - 1))
            else firstCands.indices.toList()
        fun u(k: Int, c: Int): Double = unary?.get(k)?.get(c) ?: 0.0
        // An open path needs one pass (every start at once); a closed loop needs one pass
        // per start so the wrap-around can be charged against the right first shape.
        val startGroups: List<List<Int>> = if (loop && m > 1) starts.map { listOf(it) } else listOf(starts)
        var bestTotal = Double.POSITIVE_INFINITY
        var bestPath = IntArray(m) { if (it == 0) starts[0] else 0 }
        for (group in startGroups) {
            var cost = DoubleArray(firstCands.size) { Double.POSITIVE_INFINITY }
            for (s in group) cost[s] = u(0, s)
            val back = Array(m) { IntArray(candidates[bars[it]].size) }
            for (k in 1 until m) {
                val prevC = candidates[bars[k - 1]]
                val curC = candidates[bars[k]]
                val nc = DoubleArray(curC.size) { Double.POSITIVE_INFINITY }
                for (j in curC.indices) {
                    var best = Double.POSITIVE_INFINITY
                    var arg = 0
                    for (i in prevC.indices) {
                        if (cost[i] == Double.POSITIVE_INFINITY) continue
                        val c = cost[i] + movementCost(prevC[i], curC[j])
                        if (c < best) { best = c; arg = i }
                    }
                    nc[j] = best + u(k, j)
                    back[k][j] = arg
                }
                cost = nc
            }
            val lastC = candidates[bars[m - 1]]
            var endBest = Double.POSITIVE_INFINITY
            var endArg = 0
            for (j in lastC.indices) {
                if (cost[j] == Double.POSITIVE_INFINITY) continue
                val wrap = if (loop && m > 1) movementCost(lastC[j], firstCands[group[0]]).toDouble() else 0.0
                if (cost[j] + wrap < endBest) { endBest = cost[j] + wrap; endArg = j }
            }
            if (endBest < bestTotal) {
                bestTotal = endBest
                val p = IntArray(m)
                p[m - 1] = endArg
                for (k in m - 1 downTo 1) p[k - 1] = back[k][p[k]]
                bestPath = p
            }
        }
        return bestPath
    }
}
