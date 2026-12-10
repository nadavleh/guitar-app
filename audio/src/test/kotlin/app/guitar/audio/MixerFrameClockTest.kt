package app.guitar.audio

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** Review C4: the mixer's absolute frame clock and frame-addressed voices. */
@Tag("audio")
class MixerFrameClockTest {
    private fun mixer() = VoiceMixer(sampleRate = 48000, limiterLookaheadMs = 0.0)
    private fun click() = MixVoice(BufferSource(floatArrayOf(1f)), envelope = AmpEnvelope(48000, 0.0, 0.0))

    /** Index of the first non-zero sample across [blocks] blocks of [n] frames. */
    private fun firstSound(m: VoiceMixer, blocks: Int, n: Int, beforeBlock: (Int) -> Unit = {}): Int {
        val l = FloatArray(n); val r = FloatArray(n)
        for (b in 0 until blocks) {
            beforeBlock(b)
            m.mixBlock(l, r, n)
            for (i in 0 until n) if (l[i] != 0f) return b * n + i
        }
        return -1
    }

    @Test fun `framesMixed counts mixed and idle blocks monotonically`() {
        val m = mixer()
        val l = FloatArray(128); val r = FloatArray(128)
        m.mixBlock(l, r, 128)
        m.advanceIdle(64)
        m.mixBlock(l, r, 32)
        assertEquals(224L, m.framesMixed)
        m.syncIdleClock(100)          // never goes back
        assertEquals(224L, m.framesMixed)
        m.syncIdleClock(1000)
        assertEquals(1000L, m.framesMixed)
    }

    @Test fun `a voice added at an absolute frame lands on it whenever the command is drained`() {
        // Queued before any block: onset at frame 1000.
        val a = mixer()
        a.addAtFrame(click(), 1000, 48)
        assertEquals(1000, firstSound(a, 20, 96))
        // Same target, but the command is only drained three blocks later — a relative
        // delay would now land at 288 + 1000; the absolute frame does not move.
        val b = mixer()
        assertEquals(1000, firstSound(b, 20, 96) { blk -> if (blk == 3) b.addAtFrame(click(), 1000, 48) })
    }

    @Test fun `a past frame plays at once`() {
        val m = mixer()
        assertEquals(480, firstSound(m, 10, 96) { blk -> if (blk == 5) m.addAtFrame(click(), 10, 48) })
    }
}
