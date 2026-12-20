package app.guitar.audio

import org.junit.jupiter.api.Tag
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

@Tag("audio")
class SoftLimiterTest {
    @Test
    fun `output never exceeds ceiling for a hot signal`() {
        val lim = SoftLimiter(sampleRate = 48000, ceiling = 0.944f)
        val l = FloatArray(1000) { 3f }        // way over
        val r = FloatArray(1000) { -3f }
        lim.process(l, r, 1000)
        for (i in l.indices) {
            assertTrue(l[i] in -0.9441f..0.9441f, "L[$i]=${l[i]}")
            assertTrue(r[i] in -0.9441f..0.9441f, "R[$i]=${r[i]}")
            assertTrue(!l[i].isNaN() && !r[i].isNaN())
        }
    }

    @Test
    fun `signal below ceiling passes essentially unchanged`() {
        val lim = SoftLimiter(sampleRate = 48000, ceiling = 0.944f)
        val l = FloatArray(500) { 0.2f }; val r = FloatArray(500) { 0.2f }
        lim.process(l, r, 500)
        assertTrue(l[499] in 0.19f..0.201f, "was ${l[499]}")
    }

    @Test
    fun `non-finite input produces finite bounded output`() {
        val lim = SoftLimiter(sampleRate = 48000, ceiling = 0.944f)
        val l = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.5f, 2f)
        val r = floatArrayOf(Float.POSITIVE_INFINITY, Float.NaN, 0.3f, Float.NEGATIVE_INFINITY, -5f)
        lim.process(l, r, 5)
        for (i in 0 until 5) {
            assertTrue(l[i].isFinite() && l[i] in -0.9441f..0.9441f, "L[$i]=${l[i]}")
            assertTrue(r[i].isFinite() && r[i] in -0.9441f..0.9441f, "R[$i]=${r[i]}")
        }
    }

    @Test
    fun `gain recovers gradually after a loud transient`() {
        val lim = SoftLimiter(sampleRate = 48000, ceiling = 0.944f, releaseMs = 10.0)
        val hot = FloatArray(64) { 4f }; val hotR = FloatArray(64) { 4f }
        lim.process(hot, hotR, 64)                 // drives gain down toward ceiling/4
        val quiet = FloatArray(2000) { 0.5f }; val quietR = FloatArray(2000) { 0.5f }
        lim.process(quiet, quietR, 2000)
        // The look-ahead delays everything by latencyFrames: the first QUIET sample out is
        // quiet[L]. It is still attenuated (gain hasn't recovered yet)...
        val first = lim.latencyFrames
        assertTrue(quiet[first] < 0.5f, "expected initial attenuation, got ${quiet[first]}")
        // ...and by the end the gain has recovered so output ~= input (0.5), and it's monotonic-ish up
        assertTrue(quiet[1999] > quiet[first], "release should recover upward")
        assertTrue(quiet[1999] in 0.49f..0.5001f, "should recover to ~unity, got ${quiet[1999]}")
    }

    @Test
    fun `look-ahead delays the signal by latencyFrames and is otherwise transparent`() {
        val lim = SoftLimiter(sampleRate = 48000)
        assertEquals(48, lim.latencyFrames, "1 ms at 48 kHz")
        val l = FloatArray(400) { 0.3f * kotlin.math.sin(it * 0.05f) }; val r = l.copyOf()
        val src = l.copyOf()
        lim.process(l, r, 400)
        for (i in 0 until 48) assertEquals(0f, l[i])
        for (i in 48 until 400) assertEquals(src[i - 48], l[i], 1e-7f, "sample $i")
    }

    @Test
    fun `a transient is met by a gradual attack ramp, not an instant gain step`() {
        // B7: a drum spike over a steady chord. The instant-attack limiter left the chord
        // at full level up to the spike and then dropped the gain in one sample; with the
        // look-ahead the chord is already being turned down over the preceding ~1 ms.
        val lim = SoftLimiter(sampleRate = 48000, ceiling = 0.944f)
        val n = 1000; val spikeAt = 500
        val l = FloatArray(n) { if (it == spikeAt) 3.776f else 0.2f }; val r = l.copyOf()
        lim.process(l, r, n)
        val L = lim.latencyFrames
        val outSpike = spikeAt + L
        assertEquals(0.944f, l[outSpike], 0.002f, "the spike leaves exactly at the ceiling")
        // The chord samples just before the spike are progressively attenuated...
        var prev = Float.MAX_VALUE
        for (i in outSpike - L until outSpike) {
            assertTrue(l[i] <= prev + 1e-6f, "gain must fall monotonically before the spike ($i)")
            prev = l[i]
        }
        assertTrue(l[outSpike - L / 2] < 0.19f, "half way into the ramp the chord is already ducked")
        assertTrue(l[outSpike - L / 2] > 0.06f, "but not cut to the final gain in one step")
        // ...and no single step of gain is larger than ~1/L of the total gain change.
        val totalDrop = 1f - 0.25f
        for (i in outSpike - L + 1 until outSpike) {
            val gStep = (l[i - 1] - l[i]) / 0.2f
            assertTrue(gStep <= totalDrop / L * 1.5f, "gain step $gStep at $i is too abrupt")
        }
    }

    @Test
    fun `isFlushed reports when the delay line has emptied`() {
        val lim = SoftLimiter(sampleRate = 48000)
        assertTrue(lim.isFlushed)
        val l = FloatArray(10) { 0.5f }; val r = l.copyOf()
        lim.process(l, r, 10)
        assertTrue(!lim.isFlushed, "audio is still inside the delay line")
        val z = FloatArray(lim.latencyFrames); val z2 = z.copyOf()
        lim.process(z, z2, z.size)
        assertTrue(lim.isFlushed)
    }
}
