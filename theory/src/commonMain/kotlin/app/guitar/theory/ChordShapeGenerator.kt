package app.guitar.theory

class ChordShapeGenerator(
    val maxFretSpan: Int = 4,
    val requireAllChordTones: Boolean = true,
    val minStringsPlayed: Int = 3,
    val style: VoicingStyle = VoicingStyle.Standard,
) {
    fun shapesFor(
        root: PitchClass,
        quality: ChordQuality,
        tuning: Tuning,
        frets: Int,
        fretRange: IntRange? = null,
    ): List<ChordShape> {
        require(frets >= maxFretSpan) { "frets ($frets) must be >= maxFretSpan ($maxFretSpan)" }
        // Prefer the canonical chord-dictionary voicings when they exist for this
        // (style, quality, tuning) and the user didn't restrict to a sub-range:
        //  - Standard → 5 CAGED shapes spread along the neck.
        //  - Shell    → jazz drop-2 voicings (jazzguitar.be dictionary). When the
        //    quality has no jazz drop-2 table (triads, suspended, augmented), we
        //    fall back to CAGED rather than the brute-force generator — otherwise
        //    Shell mode clusters voicings in one fret area for these chords.
        // The brute-force fallback below applies only when neither canonical table
        // has anything for the (quality, tuning) combination.
        if (fretRange == null) {
            // Cavaquinho (4-string) has its own curated voicings — try them first
            // regardless of voicing style, since CAGED is a guitar-only system.
            if (tuning.stringCount == 4) {
                val cavaq = cavaquinhoShapesFor(root, quality, tuning, frets)
                if (cavaq.isNotEmpty()) return cavaq
            }
            val canonical = when (style) {
                VoicingStyle.Standard -> cagedShapesFor(root, quality, tuning, frets)
                VoicingStyle.Shell -> {
                    val jazz = jazzShellVoicingsFor(root, quality, tuning, frets)
                    if (jazz.isNotEmpty()) jazz
                    else cagedShapesFor(root, quality, tuning, frets)
                }
            }
            if (canonical.isNotEmpty()) return canonical
        }
        val chordPcs: Set<PitchClass> = quality.notesFrom(root).toSet()
        val essentialPcs: Set<PitchClass> = when (style) {
            // Standard: every chord tone EXCEPT the perfect 5th, which is optional once the
            // chord has 4+ tones (so 7ths form compact closed voicings). Triads keep all.
            VoicingStyle.Standard -> {
                val fifth = PitchClass((root.value + 7) % 12)
                if (chordPcs.size >= 4 && fifth in chordPcs) chordPcs - fifth else chordPcs
            }
            VoicingStyle.Shell -> essentialShellIntervals(quality).map { root + it }.toSet()
        }
        val firstFret = (fretRange?.first ?: 0).coerceAtLeast(0)
        val lastFret = (fretRange?.last ?: frets).coerceAtMost(frets)
        if (firstFret > lastFret) return emptyList()

        val seen = HashSet<List<Int?>>()
        val results = ArrayList<ChordShape>()
        val chordName = "${NoteSpeller.spell(root)}${quality.symbol}"

        // Pitch-class sets as 12-bit masks: the DFS tracks the played set in an Int.
        val chordMask = maskOf(chordPcs)
        val essentialMask = maskOf(essentialPcs)
        val needMask = if (style == VoicingStyle.Standard && requireAllChordTones) {
            val fifth = PitchClass((root.value + 7) % 12)
            maskOf(if (chordPcs.size >= 4 && fifth in chordPcs) chordPcs - fifth else chordPcs)
        } else 0
        val requiredMask = needMask or essentialMask
        val n = tuning.stringCount
        val minStrings = if (style == VoicingStyle.Shell) 2 else minStringsPlayed
        val hardCap = if (n == 4) 4 else 5
        val spanCap = minOf(maxFretSpan, hardCap)
        val openMidi = IntArray(n) { tuning.openStrings[it].midi.value }

        // Enumerate every anchor window. The window covers [anchor..anchor+maxFretSpan].
        // Open strings (fret 0) are always candidates regardless of anchor, since
        // they don't require finger placement in the window. The last anchor is never
        // below the first one, so a window exactly maxFretSpan wide (5..8) still yields
        // shapes (review F2: coerceAtLeast(0) used to make it empty).
        val anchorStart = if (firstFret == 0) 0 else firstFret
        val maxAnchor = (lastFret - maxFretSpan).coerceAtLeast(anchorStart)
        for (anchor in anchorStart..maxAnchor) {
            val windowLo = maxOf(anchor, 1, firstFret)
            val windowHi = minOf(anchor + maxFretSpan, lastFret)

            // Per-string candidate lists: null (muted) first, then the open string when
            // it is a chord tone, then every chord-tone fret in the window.
            val candidates: Array<IntArray> = Array(n) { s ->
                val perString = ArrayList<Int>(8)
                perString.add(MUTED)
                if (firstFret == 0 && (chordMask shr (openMidi[s] % 12)) and 1 != 0) perString.add(0)
                for (f in windowLo..windowHi) {
                    if ((chordMask shr ((openMidi[s] + f) % 12)) and 1 != 0) perString.add(f)
                }
                perString.toIntArray()
            }

            // Depth-first over strings, in the same lexicographic order as the old
            // odometer enumeration (so results, and hence the ranking, are identical),
            // pruning a branch as soon as a monotone rule fails: fretted span, open string
            // combined with a fret above 3, adjacent unison, or too few strings left.
            val cur = IntArray(n)
            fun dfs(s: Int, played: Int, lo: Int, hi: Int, hasOpen: Boolean, mask: Int, prevMidi: Int) {
                if (played + (n - s) < minStrings) return
                if (s == n) {
                    if (mask and requiredMask != requiredMask) return
                    val frets: List<Int?> = List(n) { i -> cur[i].takeIf { it != MUTED } }
                    if (interiorMutes(frets) > 1) return
                    if (Fingering.fingersNeeded(frets) > 4) return
                    if (!seen.add(frets)) return
                    results.add(ChordShape(chordName = chordName, root = root, quality = quality,
                        frets = frets, tuning = tuning))
                    return
                }
                for (f in candidates[s]) {
                    cur[s] = f
                    if (f == MUTED) { dfs(s + 1, played, lo, hi, hasOpen, mask, -1); continue }
                    val midi = openMidi[s] + f
                    if (midi == prevMidi) continue
                    val nOpen = hasOpen || f == 0
                    val nLo = if (f > 0) minOf(lo, f) else lo
                    val nHi = if (f > 0) maxOf(hi, f) else hi
                    if (nOpen && nHi > 3) continue
                    if (nHi >= nLo && nHi - nLo > spanCap) continue
                    dfs(s + 1, played + 1, nLo, nHi, nOpen, mask or (1 shl (midi % 12)), midi)
                }
            }
            dfs(0, 0, Int.MAX_VALUE, Int.MIN_VALUE, false, 0, -1)
        }

        val ranked = results.sortedWith(
            compareByDescending<ChordShape> { it.hasRootInBass }
                .thenBy { it.position }
                .thenBy { it.mutedCount }
                .thenBy { it.fretSpan }
        )
        // 4-string instruments (cavaquinho): keep up to 5 DISTINCT voicings, preferring
        // the most compact (fewest-fret-span) ones — then lower neck position, then
        // root-in-bass. Distinct inversions that happen to start on the same fret are all
        // kept (they're genuinely different shapes, e.g. Amaj7 root-in-bass vs 7th-in-bass).
        // Prefer full (no-mute) voicings; tolerate ≤1 mute only if no full voicing exists.
        // (6-string guitar keeps every voicing.)
        if (tuning.stringCount != 4) return ranked
        val full = ranked.filter { it.mutedCount == 0 }
        val base = if (full.isNotEmpty()) full else ranked.filter { it.mutedCount <= 1 }
        // Dedupe by VOICING SHAPE (interval pattern per string), so the same shape an
        // octave up collapses to one — but distinct inversions are all kept. `base` is
        // ordered low→high, so the kept instance of each shape is its lowest position.
        fun signature(sh: ChordShape): List<Int?> = sh.notes.map { n ->
            n?.let { ((it.pitchClass.value - root.value) % 12 + 12) % 12 }
        }
        return base.distinctBy { signature(it) }
            .sortedWith(
                compareBy<ChordShape> { it.fretSpan }
                    .thenBy { it.position }
                    .thenByDescending { it.hasRootInBass }
            )
            .take(5)
    }

    companion object {
        private const val MUTED = -1

        private fun maskOf(pcs: Set<PitchClass>): Int = pcs.fold(0) { m, pc -> m or (1 shl pc.value) }

        /** Muted strings with a played string on BOTH sides (x in the middle of a grip). */
        fun interiorMutes(frets: List<Int?>): Int {
            val first = frets.indexOfFirst { it != null }
            val last = frets.indexOfLast { it != null }
            if (first < 0) return 0
            var c = 0
            for (i in first + 1 until last) if (frets[i] == null) c++
            return c
        }
    }
}
