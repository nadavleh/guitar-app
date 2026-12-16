package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Challenges in progress survive an app restart. The text is pinned: web verify area "ear"
 *  holds the same string. */
@Tag("ear")
class EarRunsTest {
    private val prog = Progression(TrainingMode.Minor, listOf(1, 4, 5, 1), setOf(2))
    private val q0 = ProgRunQuestion(
        9, prog,
        listOf("Am7" to "i7", "Dm7" to "iv7", "E7" to "V7", "Am7" to "i7")
            .map { (s, r) -> ResolvedChord(s, r, ChordLibrary.parse(s)!!.first) },
        listOf(1, null, 5, null), listOf("7", null, "", null), listOf("i7", null, "V7", null),
        listOf(false, false, true, false),
    )
    private val runs = EarRuns(
        ProgRun(0, 61_000L, listOf(true) + List(9) { null }, listOf(3) + List(9) { 0 }, setOf(0), listOf(q0)),
        IntervalRun(1, 5_000L, listOf(
            EarQuiz.IntervalQuestion(PitchClass(3), TrainingMode.Minor, 1, true, 1, 2, true, true),
            EarQuiz.IntervalQuestion(PitchClass(0), TrainingMode.Major, 12, false, null, null, false, false),
        )),
        mapOf("note2chord" to ScoreRun(4, 3, true, 900L), "augdim" to ScoreRun(0, 0, false, 0L)),
    )
    private val text = listOf(
        "prog=0\t61000\t1---------\t3000000000\t0",
        "prog0=9\tmin:1,4,5,1@2\tAm7^i7^9|Dm7^iv7^2|E7^V7^4|Am7^i7^9\t1|-|5|-\t+7|-|+|-\t+i7|-|+V7|-\t0010",
        "interval=1\t5000",
        "interval0=3\tMinor\t1\t1\t1\t2\t1\t1",
        "interval1=0\tMajor\t12\t0\t-\t-\t0\t0",
        "note2chord=4\t3\t1\t900",
        "augdim=0\t0\t0\t0",
    ).joinToString("\n")

    @Test fun `text format and round trip`() {
        assertEquals(text, EarRunsCodec.encode(runs))
        assertEquals(runs, EarRunsCodec.decode(text))
        assertEquals("", EarRunsCodec.encode(EarRuns()))
        assertEquals(EarRuns(), EarRunsCodec.decode(""))
    }

    @Test fun `a damaged run is dropped whole, the others stay`() {
        for (bad in listOf("\t61000\t1---" to "\t61000\t1--", "min:1,4,5,1@2" to "min:1,4,5", "E7^V7^4" to "E7^V7^12", "prog=0" to "prog=1")) {
            val r = EarRunsCodec.decode(text.replace(bad.first, bad.second))
            assertNull(r.progression, "$bad")
            assertEquals(runs.interval, r.interval)
        }
        assertNull(EarRunsCodec.decode(text.replace("interval1=0", "interval1=x")).interval)
        assertNull(EarRunsCodec.decode("flavor=2\t4\t1\t0").scores["flavor"])   // more points than questions
        assertNull(EarRunsCodec.decode("flavor=10\t4\t1\t0").scores["flavor"])
    }

    @Test fun `an answered question resumes on the next one`() {
        assertEquals(5, ScoreRun(4, 3, true, 0L).resumeIndex)
        assertEquals(4, ScoreRun(4, 3, false, 0L).resumeIndex)
        assertEquals(EarRunsCodec.TOTAL, ScoreRun(9, 3, true, 0L).resumeIndex)
    }
}
