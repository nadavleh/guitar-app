package app.guitar.theory

import org.junit.jupiter.api.Tag
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The trouble drill (web twin pinned to the same values in test/verify/trouble.ts). */
@Tag("ear")
class TroubleDrillTest {
    private val confusions = listOf(
        BarConfusion(true, 1, 6, 4, 1000L),    // I -> vi heard as IV
        BarConfusion(true, 1, 6, 4, 2000L),
        BarConfusion(false, 1, 3, 6, 3000L),   // i -> bIII heard as bVI
    )
    private val missed = linkedMapOf("maj:1,6,4,5" to 2, "bad" to 9)
    private val intervals = listOf(IntervalMiss(5, true, 7, 60, 1L))   // P4 up

    @Test fun `storage round trip drops bad rows`() {
        val enc = TroubleDrill.encode(confusions)
        assertEquals("1,1,6,4,1000;1,1,6,4,2000;0,1,3,6,3000", enc)
        assertEquals(confusions, TroubleDrill.decode("$enc;1,0,6,4,5;x;1,1,6,4,-3"))
        assertEquals(TroubleDrill.MAX_KEPT, (1..600).fold(emptyList<BarConfusion>()) { l, i -> TroubleDrill.append(l, confusions[0].copy(dateMillis = i.toLong())) }.size)
    }

    @Test fun `confusions of a question - only wrong bars, with the move into them`() {
        val p = Progression(TrainingMode.Major, listOf(1, 6, 4, 5))
        assertEquals(listOf(BarConfusion(true, 5, 1, 4, 7L), BarConfusion(true, 1, 6, 3, 7L)),
            TroubleDrill.confusionsOf(p, listOf(4, 3, 4, null), 7L))
    }

    @Test fun `weights, list and pick`() {
        val w = TroubleDrill.moveWeights(confusions, missed, intervals)
        val shown = w.entries.joinToString(" ") { "${it.key}=${it.value}" }
        assertEquals("maj:1>6=10 min:1>3=4 maj:6>4=2 maj:4>5=2 maj:5>1=3 maj:1>4=1 maj:2>5=1 maj:3>6=1 maj:6>2=1 maj:7>3=1 min:1>4=1 min:2>5=1 min:3>6=1 min:4>7=1 min:5>1=1 min:7>3=1", shown)
        val list = TroubleDrill.build(w, TroubleDrill.candidates(true, true))
        assertEquals("maj:1,6,4,5/17/maj:1>6 maj:4,5,1,6/17/maj:1>6 maj:1,6,2,5/15/maj:1>6 maj:6,2,5,1/15/maj:1>6 maj:1,6,3,5/13/maj:1>6 maj:1,6,4,1/12/maj:1>6 maj:1,6,3,4/10/maj:1>6 maj:1,6,5,4/10/maj:1>6 maj:1,4,5,1/6/maj:5>1 min:1,3,6,5@3/6/min:1>3", list.joinToString(" ") { "${EarTraining.progressionKey(it.prog)}/${it.score}/${it.topMove}" })
        assertEquals("I → vi", TroubleDrill.moveLabel("maj:1>6"))
        assertEquals("i → bIII", TroubleDrill.moveLabel("min:1>3"))
        assertTrue(list.isNotEmpty() && list.size <= TroubleDrill.LIST_SIZE)
        val rng = Random(7)
        repeat(50) { assertTrue(EarTraining.progressionKey(TroubleDrill.pick(list, "maj:1,6,4,5", rng)!!.prog) != "maj:1,6,4,5") }
        assertEquals(emptyList(), TroubleDrill.build(emptyMap(), TroubleDrill.candidates(true, true)))
        assertTrue(TroubleDrill.candidates(true, false).all { it.mode == TrainingMode.Major })
    }
}
