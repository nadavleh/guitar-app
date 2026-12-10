package app.guitar.audio

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Review C5 / D5: a whole strum placed at an absolute frame, scheduled chokes and the
 *  tonic-emphasis gains. Mirrored by chorect-web test/verify/audio.ts. */
@Tag("audio")
class ChordAtFrameTest {
    private val sr = 48000
    private fun mixer() = VoiceMixer(sampleRate = sr, limiterLookaheadMs = 0.0)
    private fun click(delay: Int = 0) = MixVoice(BufferSource(floatArrayOf(1f)), delayFrames = delay,
        envelope = AmpEnvelope(sr, 0.0, 0.0), group = AudioEngine.PITCHED_GROUP)

    /** Frames at which any sample is non-zero, over [blocks] blocks of [n]. */
    private fun onsets(m: VoiceMixer, blocks: Int, n: Int, beforeBlock: (Int) -> Unit = {}): List<Int> {
        val l = FloatArray(n); val r = FloatArray(n)
        val out = ArrayList<Int>()
        for (b in 0 until blocks) {
            beforeBlock(b)
            m.mixBlock(l, r, n)
            for (i in 0 until n) if (l[i] != 0f) out.add(b * n + i)
        }
        return out
    }

    @Test fun `a strum queued at an absolute frame keeps its spacing whenever it is drained`() {
        val strum = 480
        val a = mixer()
        // Drained three blocks late: string 0 still lands on frame 5000, the others strum after.
        val got = onsets(a, 100, 128) { b ->
            if (b == 3) a.addAllAtFrame(listOf(click(0), click(strum), click(2 * strum)), 5000, 48)
        }
        assertEquals(listOf(5000, 5000 + strum, 5000 + 2 * strum), got)
    }

    @Test fun `a scheduled gate shifts with the chord onset`() {
        val m = mixer()
        val v = MixVoice(ConstSource(), envelope = AmpEnvelope(sr, 0.0, 0.0))
        v.releaseIn = 256                        // a gate 256 frames after the voice's own onset
        val l = FloatArray(64); val r = FloatArray(64)
        m.addAllAtFrame(listOf(v), 1024, 48)
        var last = -1
        for (b in 0 until 60) {
            m.mixBlock(l, r, 64)
            for (i in 0 until 64) if (l[i] != 0f) last = b * 64 + i
        }
        assertTrue(last in 1024 + 256 - 64..1024 + 256 + 64, "gate at $last")
    }

    @Test fun `a scheduled choke releases the old chord at the new onset, not the new one`() {
        val m = mixer()
        val old = MixVoice(ConstSource(), envelope = AmpEnvelope(sr, 0.0, 0.0), group = AudioEngine.PITCHED_GROUP)
        m.addAllAndCap(listOf(old), 48)
        m.releaseGroupAtFrame(AudioEngine.PITCHED_GROUP, 2048)
        val fresh = MixVoice(ConstSource(), envelope = AmpEnvelope(sr, 0.0, 0.0), group = AudioEngine.PITCHED_GROUP)
        m.addAllAtFrame(listOf(fresh), 2048, 48)
        val l = FloatArray(64); val r = FloatArray(64)
        val level = FloatArray(80)
        for (b in 0 until 80) { m.mixBlock(l, r, 64); level[b] = l[0] }
        val one = level[2]                       // old alone
        assertTrue(one > 0f)
        assertEquals(one, level[2047 / 64], 1e-4f, "old still sounding just before the onset")
        assertEquals(one, level[79], 1e-4f, "only the new chord after it")
    }

    @Test fun `tonic emphasis reproduces the old note-plus-chord levels`() {
        val midis = listOf(48, 52, 55, 60)       // C3 E3 G3 C4, tonic = C3 (index 0)
        val boost = 0.4f
        val g = ChordGains.tonicEmphasis(midis, 0, boost, 0.95, 0.62)
        val n = midis.size
        fun chordLevel(i: Int) = 0.62 / sqrt(n.toDouble()) * ChordGains.bassBoost(midis[i], 48, 60, boost) * g[i]
        assertTrue(abs(chordLevel(0) - 0.95) < 1e-6, "tonic as loud as a lone 0.95 note")
        // The rest as in the old 3-note chord (E3 G3 C4).
        for (i in 1 until n) {
            val old = 0.62 / sqrt(3.0) * ChordGains.bassBoost(midis[i], 52, 60, boost)
            assertTrue(abs(chordLevel(i) - old) < 1e-6, "note $i")
        }
        assertEquals(List(4) { 1f }, ChordGains.tonicEmphasis(midis, -1, boost, 0.95, 0.62))
    }

    @Test fun `per-note gains scale single strings of a chord`() {
        val pv = PitchedVoices(sr)
        val plain = pv.chord(listOf(48, 52, 55), 20, 500, Timbre.Clarity, 0f, null, 1f, 0f, 1L)
        val lifted = pv.chord(listOf(48, 52, 55), 20, 500, Timbre.Clarity, 0f, null, 1f, 0f, 1L,
            noteGains = listOf(2f, 1f, 1f))
        assertEquals(plain[0].gain * 2f, lifted[0].gain, 1e-6f)
        assertEquals(plain[1].gain, lifted[1].gain, 1e-6f)
        // Out-of-range notes are dropped together with their gain.
        val filtered = pv.chord(listOf(-5, 52), 20, 500, Timbre.Clarity, 0f, null, 1f, 0f, 1L, noteGains = listOf(9f, 3f))
        assertEquals(1, filtered.size)
        assertEquals(3f, filtered[0].gain / pv.chord(listOf(52), 20, 500, Timbre.Clarity, 0f, null, 1f, 0f, 1L)[0].gain, 1e-5f)
    }

    /** Endless 1.0 signal. */
    private class ConstSource : VoiceSource {
        override val isFinished = false
        override fun render(out: FloatArray, count: Int): Int { out.fill(1f, 0, count); return count }
    }
}
