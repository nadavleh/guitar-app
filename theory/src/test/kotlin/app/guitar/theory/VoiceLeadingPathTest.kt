package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Review F1: whole-progression voice leading (Viterbi), loop wrap-around, open strings
 *  priced as a fixed small cost, repeated chords keep their grip. */
@Tag("chords")
class VoiceLeadingPathTest {

    private val gen = ChordShapeGenerator()
    private val std = Tunings.standard
    private val cav = Tunings.cavaqDgbe

    private fun sh(vararg f: Int?): ChordShape =
        ChordShape(chordName = "X", root = PitchClass.C, quality = ChordLibrary.qualities[""]!!,
            frets = f.toList() + List(6 - f.size) { null }, tuning = std)

    private fun greedy(cands: List<List<ChordShape>>, first: Int): List<ChordShape> {
        val out = ArrayList<ChordShape>()
        var prev: ChordShape? = null
        for ((i, c) in cands.withIndex()) {
            val pick = if (i == 0) c[first] else c[VoiceLeading.pickMinMovement(prev!!, c)]
            out.add(pick); prev = pick
        }
        return out
    }

    private val progressions = listOf(
        listOf("C", "Am", "F", "G"), listOf("Dm7", "G7", "Cmaj7", "A7"),
        listOf("E", "A", "B7", "E"), listOf("F#m7b5", "B7", "Em", "C", "D", "G"),
        listOf("Bb", "Gm", "Eb", "F7"), listOf("Am7", "D7", "Gmaj7", "Cmaj7", "F#m7b5", "B7", "Em"),
    )

    @Test fun `open string costs a fixed small amount, not the distance`() {
        assertEquals(VoiceLeading.OPEN_STRING_COST, VoiceLeading.movementCost(sh(0), sh(9)))
        assertEquals(VoiceLeading.OPEN_STRING_COST, VoiceLeading.movementCost(sh(7), sh(0)))
        assertEquals(0, VoiceLeading.movementCost(sh(0), sh(0)))
        assertEquals(4, VoiceLeading.movementCost(sh(3), sh(7)))
    }

    @Test fun `whole-path cost is never above the greedy path, open and looped`() {
        for (tuning in listOf(std, cav)) for (prog in progressions) {
            val cands = prog.map { s ->
                val (r, q) = ChordLibrary.parse(s)!!
                if (tuning.stringCount == 4) cavaquinhoVoicingPool(r, q, tuning, maxFret = 14)
                else gen.shapesFor(r, q, tuning, 14)
            }
            for (first in cands[0].indices) {
                val g = greedy(cands, first)
                for (loop in listOf(false, true)) {
                    val v = VoiceLeading.bestPath(cands, loop = loop, fixedFirst = first)
                        .mapIndexed { i, k -> cands[i][k!!] }
                    assertEquals(cands[0][first], v[0])
                    assertTrue(VoiceLeading.pathCost(v, loop) <= VoiceLeading.pathCost(g, loop),
                        "$prog loop=$loop: viterbi ${VoiceLeading.pathCost(v, loop)} > greedy ${VoiceLeading.pathCost(g, loop)}")
                }
            }
        }
    }

    @Test fun `greedy trap - an early cheap move that forces an expensive one is avoided`() {
        // From A, greedy takes B1 (cost 1) and then must jump to C (cost 5);
        // the whole-path choice takes B2 (cost 2) and reaches C for 2.
        val a = sh(5)
        val b1 = sh(6); val b2 = sh(3)
        val c = sh(1)
        val cands = listOf(listOf(a), listOf(b1, b2), listOf(c, sh(16)))
        val g = greedy(cands, 0)
        val v = VoiceLeading.bestPath(cands).mapIndexed { i, k -> cands[i][k!!] }
        assertEquals(listOf(a, b2, c), v)
        assertTrue(VoiceLeading.pathCost(v) < VoiceLeading.pathCost(g))
    }

    @Test fun `a loop pays the wrap-around back to the first grip`() {
        val a = sh(5)
        val cands = listOf(listOf(a), listOf(sh(9)), listOf(sh(10), sh(7)))
        // Open: 9 -> 10 (1) beats 9 -> 7 (2). Looped, 10 -> 5 costs 5 but 7 -> 5 only 2.
        val open = VoiceLeading.bestPath(cands).mapIndexed { i, k -> cands[i][k!!] }
        assertEquals(sh(10), open[2])
        val v = VoiceLeading.bestPath(cands, loop = true).mapIndexed { i, k -> cands[i][k!!] }
        assertEquals(listOf(a, sh(9), sh(7)), v)
    }

    @Test fun `a repeated chord keeps its grip unless voice leading clearly wants another`() {
        val c1 = sh(3); val c2 = sh(8)
        val x = sh(5)
        // C - X - C: the second C costs 2 back to c1 or 3 to c2: keeps c1 anyway.
        val cands = listOf(listOf(c1, c2), listOf(x), listOf(c2, c1))
        val pick = VoiceLeading.bestPath(cands, fixedFirst = 0, keys = listOf("C", "X", "C"))
        assertEquals(c1, cands[2][pick[2]!!])
        // Within the slack (2) the old grip is kept even when another is slightly cheaper.
        val y = sh(6)
        val cands2 = listOf(listOf(c1, c2), listOf(y), listOf(c2, c1))
        val pick2 = VoiceLeading.bestPath(cands2, fixedFirst = 0, keys = listOf("C", "Y", "C"))
        assertEquals(c1, cands2[2][pick2[2]!!], "3 vs 2: within the slack, keep the grip")
        // Far beyond the slack it switches.
        val z = sh(12)
        val cands3 = listOf(listOf(c1, c2), listOf(z), listOf(c1, sh(11)))
        val pick3 = VoiceLeading.bestPath(cands3, fixedFirst = 0, keys = listOf("C", "Z", "C"))
        assertEquals(sh(11), cands3[2][pick3[2]!!])
    }

    @Test fun `empty bars carry the movement across`() {
        val cands = listOf(listOf(sh(5)), emptyList(), listOf(sh(12), sh(6)))
        val pick = VoiceLeading.bestPath(cands)
        assertEquals(listOf(0, null, 1), pick)
    }
}
