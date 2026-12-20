package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Review F2: the brute-force generator moved from an odometer enumeration (a list per
 * combination, a HashSet per validity check) to a pruned depth-first search with a
 * pitch-class bitmask, and gained two playability filters (at most one interior mute,
 * at most four fingers). This pins the DFS against a verbatim copy of the OLD algorithm:
 * the outputs must be identical once the old output is passed through the new filters.
 */
@Tag("chords")
class ChordShapeGeneratorDfsTest {

    private val qualities = listOf("", "m", "7", "maj7", "m7", "m7b5", "dim7", "aug", "sus4",
        "9", "m9", "6add9", "13", "m13", "7b9", "mMaj7")

    @Test fun `DFS output equals the old enumeration filtered by the new rules`() {
        var compared = 0
        for (tuning in listOf(Tunings.standard, Tunings.dropD, Tunings.cavaqDgbe)) {
            for (style in VoicingStyle.values()) {
                val gen = ChordShapeGenerator(style = style)
                for (sym in qualities) {
                    val q = ChordLibrary.qualities[sym] ?: continue
                    for (root in listOf(PitchClass.C, PitchClass.E, PitchClass.G, PitchClass.A, PitchClass(10))) {
                        for (range in listOf(0..12, 3..9, 5..8)) {
                            val got = gen.shapesFor(root, q, tuning, 14, fretRange = range).map { it.frets }
                            val want = reference(gen, root, q, tuning, 14, range)
                            assertEquals(want, got, "$root$sym $style ${tuning.stringCount}-string $range")
                            compared++
                        }
                    }
                }
            }
        }
        assertTrue(compared > 200)
    }

    @Test fun `a window exactly maxFretSpan wide yields shapes (anchor range fix)`() {
        val gen = ChordShapeGenerator()
        val shapes = gen.shapesFor(PitchClass.A, ChordLibrary.qualities[""]!!, Tunings.standard, 14, fretRange = 5..8)
        assertTrue(shapes.isNotEmpty(), "A major in frets 5..8 (window = maxFretSpan) must have the E-shape barre")
        assertTrue(shapes.any { it.frets == listOf(5, 7, 7, 6, 5, 5) })
    }

    @Test fun `new filters reject interior double mutes and five-finger grips`() {
        assertEquals(2, ChordShapeGenerator.interiorMutes(listOf(3, null, null, 2, 1, 0)))
        assertEquals(0, ChordShapeGenerator.interiorMutes(listOf(null, null, 2, 2, 2, null)))
        assertEquals(3, Fingering.fingersNeeded(listOf(null, 3, 2, 0, 1, 0)))       // open C
        assertEquals(5, Fingering.fingersNeeded(listOf(1, 2, 3, 4, 5, null)))
        assertEquals(4, Fingering.fingersNeeded(listOf(3, 5, 5, 4, 3, 3)))     // E-shape barre
        val gen = ChordShapeGenerator()
        for (sym in qualities) {
            val q = ChordLibrary.qualities[sym] ?: continue
            for (sh in gen.shapesFor(PitchClass.C, q, Tunings.standard, 14, fretRange = 0..12)) {
                assertTrue(ChordShapeGenerator.interiorMutes(sh.frets) <= 1, "${sh.frets}")
                assertTrue(Fingering.fingersNeeded(sh.frets) <= 4, "${sh.frets}")
            }
        }
    }

    // ---------- reference: the pre-F2 algorithm, kept verbatim (+ anchor fix + new filters) ----------

    private fun reference(
        g: ChordShapeGenerator, root: PitchClass, quality: ChordQuality, tuning: Tuning,
        frets: Int, fretRange: IntRange,
    ): List<List<Int?>> {
        val chordPcs: Set<PitchClass> = quality.notesFrom(root).toSet()
        val essentialPcs: Set<PitchClass> = when (g.style) {
            VoicingStyle.Standard -> {
                val fifth = PitchClass((root.value + 7) % 12)
                if (chordPcs.size >= 4 && fifth in chordPcs) chordPcs - fifth else chordPcs
            }
            VoicingStyle.Shell -> essentialShellIntervals(quality).map { root + it }.toSet()
        }
        val firstFret = fretRange.first.coerceAtLeast(0)
        val lastFret = fretRange.last.coerceAtMost(frets)
        val seen = HashSet<List<Int?>>()
        val results = ArrayList<ChordShape>()
        val anchorStart = if (firstFret == 0) 0 else firstFret
        val maxAnchor = (lastFret - g.maxFretSpan).coerceAtLeast(anchorStart)
        for (anchor in anchorStart..maxAnchor) {
            val windowLo = maxOf(anchor, 1, firstFret)
            val windowHi = minOf(anchor + g.maxFretSpan, lastFret)
            val candidates: List<List<Int?>> = (0 until tuning.stringCount).map { s ->
                val perString = ArrayList<Int?>(8)
                perString.add(null)
                if (firstFret == 0 && tuning.openStrings[s].pitchClass in chordPcs) perString.add(0)
                for (f in windowLo..windowHi) {
                    if (Fretboard.noteAt(tuning, FretPosition(s, f)).pitchClass in chordPcs) perString.add(f)
                }
                perString
            }
            val n = candidates.size
            val idx = IntArray(n)
            while (true) {
                val sf = List(n) { candidates[it][idx[it]] }
                if (isValidOld(g, sf, chordPcs, essentialPcs, tuning, root) &&
                    ChordShapeGenerator.interiorMutes(sf) <= 1 && Fingering.fingersNeeded(sf) <= 4 &&
                    seen.add(sf)
                ) results.add(ChordShape(chordName = "x", root = root, quality = quality, frets = sf, tuning = tuning))
                var i = n - 1
                while (i >= 0) { idx[i]++; if (idx[i] < candidates[i].size) break; idx[i] = 0; i-- }
                if (i < 0) break
            }
        }
        val ranked = results.sortedWith(
            compareByDescending<ChordShape> { it.hasRootInBass }
                .thenBy { it.position }.thenBy { it.mutedCount }.thenBy { it.fretSpan })
        if (tuning.stringCount != 4) return ranked.map { it.frets }
        val full = ranked.filter { it.mutedCount == 0 }
        val base = if (full.isNotEmpty()) full else ranked.filter { it.mutedCount <= 1 }
        fun signature(sh: ChordShape): List<Int?> = sh.notes.map { nn ->
            nn?.let { ((it.pitchClass.value - root.value) % 12 + 12) % 12 }
        }
        return base.distinctBy { signature(it) }
            .sortedWith(compareBy<ChordShape> { it.fretSpan }.thenBy { it.position }.thenByDescending { it.hasRootInBass })
            .take(5).map { it.frets }
    }

    private fun isValidOld(
        g: ChordShapeGenerator, shapeFrets: List<Int?>, chordPcs: Set<PitchClass>,
        essentialPcs: Set<PitchClass>, tuning: Tuning, root: PitchClass,
    ): Boolean {
        var played = 0
        var minFretted = Int.MAX_VALUE
        var maxFretted = Int.MIN_VALUE
        var hasOpen = false
        val playedPcs = HashSet<PitchClass>()
        val midis = arrayOfNulls<Int>(shapeFrets.size)
        for (i in shapeFrets.indices) {
            val f = shapeFrets[i] ?: continue
            played++
            if (f == 0) hasOpen = true
            if (f > 0) { if (f < minFretted) minFretted = f; if (f > maxFretted) maxFretted = f }
            val note = Fretboard.noteAt(tuning, FretPosition(i, f))
            midis[i] = note.midi.value
            playedPcs.add(note.pitchClass)
        }
        val minStrings = if (g.style == VoicingStyle.Shell) 2 else g.minStringsPlayed
        if (played < minStrings) return false
        for (i in 0 until shapeFrets.size - 1) {
            val a = midis[i]; val b = midis[i + 1]
            if (a != null && b != null && a == b) return false
        }
        if (hasOpen && maxFretted != Int.MIN_VALUE && maxFretted > 3) return false
        if (minFretted != Int.MAX_VALUE) {
            val span = maxFretted - minFretted
            val hardCap = if (tuning.stringCount == 4) 4 else 5
            if (span > g.maxFretSpan || span > hardCap) return false
        }
        if (g.style == VoicingStyle.Standard && g.requireAllChordTones) {
            val fifth = PitchClass((root.value + 7) % 12)
            val need = if (chordPcs.size >= 4 && fifth in chordPcs) chordPcs - fifth else chordPcs
            if (!playedPcs.containsAll(need)) return false
        }
        if (!playedPcs.containsAll(essentialPcs)) return false
        return true
    }
}
