package app.guitar.theory

import org.junit.jupiter.api.Tag
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Drum looper / block player scheduling rules and the cavaquinho loop voicing (review G1). */
@Tag("drums")
@Tag("cavaq")
class DrumPlaybackTest {

    private val inst = PercussionCatalog.Pandeiro
    private fun phrase(label: String, swing: Int = 0, returns: Boolean = false, first: Int? = 3) =
        PercussionBuiltins.PresetTrack(label, inst, listOf(first) + List(15) { null }, swing = swing, addsReturnDownbeat = returns)

    @Test fun `block columns - opening on the first pass only, cells after`() {
        val open = phrase("open"); val a = phrase("a"); val b = phrase("b")
        val t = BlockTrack(inst, listOf(a, null, b), opening = open)
        assertNull(DrumPlayback.blockPhraseAt(t, -1, 3))
        assertEquals(open, DrumPlayback.blockPhraseAt(t, 0, 3))
        assertNull(DrumPlayback.blockPhraseAt(t, 1, 3))
        assertEquals(b, DrumPlayback.blockPhraseAt(t, 2, 3))
        assertEquals(a, DrumPlayback.blockPhraseAt(t, 3, 3), "the loop plays cells[0], not the opening")
        assertEquals(a, DrumPlayback.blockPhraseAt(BlockTrack(inst, listOf(a, b, b)), 0, 3))
    }

    @Test fun `return rule reads what actually sounded before`() {
        val ret = phrase("ret", returns = true)
        val next = phrase("next", first = null)
        val t = BlockTrack(inst, listOf(next, ret), opening = null)
        // Column 0 follows nothing: unchanged. Column 2 (= cells[0]) follows `ret`: forced downbeat.
        assertNull(DrumPlayback.blockLaneTemplate(t, 0, 2)!![0])
        assertEquals(0, DrumPlayback.blockLaneTemplate(t, 2, 2)!![0])
        assertNull(DrumPlayback.blockLaneTemplate(BlockTrack(inst, listOf(null, ret)), 0, 2))
    }

    @Test fun `block hit offsets - straight is zero, swing only moves off-beats`() {
        val m = PercussionMeter.DEFAULT
        for (sl in 0 until 16) assertEquals(0.0, DrumPlayback.blockHitOffsetMs(sl, 100, 0, m), 1e-9)
        assertEquals(0.0, DrumPlayback.blockHitOffsetMs(0, 100, 60, m), 1e-9)
        assertEquals(0.0, DrumPlayback.blockHitOffsetMs(4, 100, 60, m), 1e-9)
        assertTrue(abs(DrumPlayback.blockHitOffsetMs(1, 100, 60, m)) > 1.0)
    }

    @Test fun `cell voice and gain`() {
        assertEquals(2, DrumPlayback.cellVoice(2))
        assertEquals(2, DrumPlayback.cellVoice(PERCUSSION_ACCENT + 2))
        assertEquals(0.5f, DrumPlayback.cellGain(1, 0.5f))
        assertEquals(0.5f * 1.4f, DrumPlayback.cellGain(PERCUSSION_ACCENT + 1, 0.5f))
        assertEquals(0.5f * 1f * PERCUSSION_DYN_FACTORS[2], DrumPlayback.cellGain(2 * PERCUSSION_DYN + 1, 0.5f))
    }

    @Test fun `track swing - global wins when on, prefix is flat when swings match`() {
        assertEquals(30, DrumPlayback.effectiveTrackSwing(30, 70))
        assertEquals(70, DrumPlayback.effectiveTrackSwing(0, 70))
        val m = PercussionMeter.DEFAULT
        val same = DrumPlayback.trackOnsetDeltaPrefix(m, 100, m.totalSlots, 0, SwingModel.Default, 0, SwingModel.Default)
        assertEquals(m.totalSlots + 1, same.size)
        assertTrue(same.all { it == 0.0 })
        val swung = DrumPlayback.trackOnsetDeltaPrefix(m, 100, m.totalSlots, 60, SwingModel.Default, 0, SwingModel.Default)
        assertTrue(swung.any { it != 0.0 })
        for (k in 0..m.totalSlots step 4) assertEquals(0.0, swung[k], 1e-9, "beats stay on the grid")
    }

    @Test fun `cavaquinho loop voicing - one grip per bar, bar 0 at the chosen position`() {
        val tuning = Tunings.cavaqDgbd
        val seq = CavaqSequences.ALL.first()
        val resolved = seq.prog.resolve(PitchClass.G)
        val starts = CavaqProgVoicing.firstShapes(resolved, tuning, 14)
        assertTrue(starts.size >= 2)
        assertEquals(starts.size, CavaqProgVoicing.positionCount(resolved, tuning, 14))
        val mins = starts.map { s -> s.frets.filterNotNull().minOrNull() ?: 0 }
        assertEquals(mins.sorted(), mins, "positions run low to high")
        for (pos in listOf(0, 1, 99)) {
            val shapes = CavaqProgVoicing.shapes(resolved, tuning, pos, 14)
            assertEquals(resolved.size, shapes.size)
            assertEquals(starts[pos.coerceAtMost(starts.size - 1)], shapes[0])
        }
        assertEquals(1, CavaqProgVoicing.positionCount(emptyList(), tuning, 14))
    }
}
