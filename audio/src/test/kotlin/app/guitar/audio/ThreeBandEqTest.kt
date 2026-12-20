package app.guitar.audio

import org.junit.jupiter.api.Tag
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

@Tag("audio")
class ThreeBandEqTest {
    private val SR = 44100
    private fun tone(freq: Double, n: Int) = FloatArray(n) { (0.5 * sin(2 * PI * freq * it / SR)).toFloat() }
    // RMS of the second half (after filter settling)
    private fun rms(x: FloatArray): Double {
        var s = 0.0; val from = x.size / 2
        for (i in from until x.size) s += x[i].toDouble() * x[i]
        return sqrt(s / (x.size - from))
    }
    private fun runEq(eq: ThreeBandEq, freq: Double): Double {
        val l = tone(freq, SR); val r = tone(freq, SR)
        eq.process(l, r, l.size)
        return rms(l)
    }

    @Test fun `flat is exact passthrough`() {
        val eq = ThreeBandEq(SR); eq.setGainsDb(0f, 0f, 0f)
        val l = tone(440.0, 1000); val r = tone(440.0, 1000)
        val lin = l.copyOf()
        eq.process(l, r, l.size)
        for (i in l.indices) assertEquals(lin[i], l[i], 1e-6f)
    }

    @Test fun `bass boost raises lows, leaves highs about unchanged`() {
        val ref = rms(tone(80.0, SR))                 // input level of an 80 Hz tone
        val boost = ThreeBandEq(SR).also { it.setGainsDb(9f, 0f, 0f) }
        assertTrue(runEq(boost, 80.0) > ref * 1.5, "80 Hz should be boosted")
        val flatHi = ThreeBandEq(SR).also { it.setGainsDb(9f, 0f, 0f) }
        val hiRef = rms(tone(6000.0, SR))
        assertTrue(runEq(flatHi, 6000.0) in (hiRef * 0.8)..(hiRef * 1.2), "6 kHz ~unchanged by bass")
    }

    @Test fun `treble boost raises highs`() {
        val hiRef = rms(tone(8000.0, SR))
        val eq = ThreeBandEq(SR).also { it.setGainsDb(0f, 0f, 9f) }
        assertTrue(runEq(eq, 8000.0) > hiRef * 1.5, "8 kHz should be boosted")
    }

    @Test fun `mid cut at 700Hz reduces a 700Hz tone`() {
        val ref = rms(tone(700.0, SR))
        val eq = ThreeBandEq(SR).also { it.setGainsDb(0f, -9f, 0f) }
        assertTrue(runEq(eq, 700.0) < ref * 0.6, "700 Hz should be cut")
    }

    @Test fun `stable and bounded for full-scale input`() {
        val eq = ThreeBandEq(SR).also { it.setGainsDb(12f, 12f, 12f) }
        val l = FloatArray(SR) { 1f }; val r = FloatArray(SR) { 1f }
        eq.process(l, r, l.size)
        for (v in l) assertTrue(v.isFinite() && kotlin.math.abs(v) < 20f, "bounded: $v")
    }

    @Test fun `speaker bass boost lifts lows, leaves highs, and is passthrough when off`() {
        val b = SpeakerBassBoost(SR)
        val off = tone(100.0, 1000); val offR = off.copyOf(); val ref = off.copyOf()
        b.process(off, offR, off.size)
        for (i in off.indices) assertEquals(ref[i], off[i], 0f)
        b.enabled = true
        fun gainAt(f: Double): Double {
            val l = tone(f, SR); val r = tone(f, SR); val dry = rms(tone(f, SR))
            b.process(l, r, l.size); return 20 * kotlin.math.log10(rms(l) / dry)
        }
        assertTrue(gainAt(80.0) > 4.5, "lows lifted")
        assertTrue(kotlin.math.abs(gainAt(4000.0)) < 0.5, "highs untouched")
    }

    @Test fun `gain changes glide over about 20 ms instead of jumping`() {
        // B9: a dragged slider swapped coefficients mid-stream (zipper noise). Now the
        // applied gain walks to the target, so right after a +12 dB bass change an 80 Hz
        // tone is still near its old level, and it reaches the full boost after ~20 ms.
        val eq = ThreeBandEq(SR)
        eq.setGainsDb(0f, 0.5f, 0f)                      // active, nearly flat
        val warm = tone(80.0, SR / 2)
        eq.process(warm, warm.copyOf(), warm.size)
        eq.setGainsDb(12f, 0.5f, 0f)
        val n = SR / 2
        val l = FloatArray(n) { (0.5 * sin(2 * PI * 80.0 * (it + SR / 2) / SR)).toFloat() }
        val src = l.copyOf()
        eq.process(l, l.copyOf(), n)
        // First 2 ms: well under the +12 dB (x4) boost.
        val w = SR / 500
        val early = (0 until w).maxOf { kotlin.math.abs(l[it]) } / (0 until w).maxOf { kotlin.math.abs(src[it]) }
        assertTrue(early < 1.6f, "gain jumped immediately: x$early")
        // Steady state (second half): the full boost.
        val late = rms(l) / rms(src)
        assertTrue(late > 3.0, "boost should be fully applied later: x$late")
    }

    @Test fun `gliding back to flat ends in exact bypass`() {
        val eq = ThreeBandEq(SR)
        eq.setGainsDb(6f, 0f, 0f)
        val a = tone(200.0, SR / 10); eq.process(a, a.copyOf(), a.size)
        eq.setGainsDb(0f, 0f, 0f)
        val b = tone(200.0, SR / 10); eq.process(b, b.copyOf(), b.size)   // 100 ms > 20 ms glide
        val c = tone(440.0, 1000); val ref = c.copyOf()
        eq.process(c, c.copyOf(), c.size)
        for (i in c.indices) assertEquals(ref[i], c[i], 0f, "bypassed again at $i")
    }
}
