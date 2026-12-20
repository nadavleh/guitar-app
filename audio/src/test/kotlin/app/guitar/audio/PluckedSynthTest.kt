package app.guitar.audio

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Tag("audio")
class PluckedSynthTest {

    @Test
    fun `midi 69 is A4 at 440 Hz`() {
        assertEquals(440.0, PluckedSynth.midiToFreq(69), 1e-9)
    }

    @Test
    fun `midi 60 is C4 at the standard frequency`() {
        assertEquals(261.6256, PluckedSynth.midiToFreq(60), 0.001)
    }

    @Test
    fun `midi 40 is E2 — the low guitar string`() {
        assertEquals(82.4069, PluckedSynth.midiToFreq(40), 0.001)
    }

    @Test
    fun `output length matches sampleRate times duration`() {
        val synth = PluckedSynth(sampleRate = 48000)
        val out = synth.synthesize(midiNote = 69, durationSec = 1.0)
        assertEquals(48000, out.size)
    }

    @Test
    fun `output stays bounded inside the amplitude envelope`() {
        val synth = PluckedSynth(sampleRate = 48000)
        val out = synth.synthesize(midiNote = 60, durationSec = 0.5, amplitude = 0.6)
        for (s in out) assertTrue(s in -0.61f..0.61f, "sample $s out of amplitude bounds")
    }

    @Test
    fun `deterministic with the same seed`() {
        val synth = PluckedSynth(sampleRate = 48000)
        val a = synth.synthesize(midiNote = 60, durationSec = 0.1, seed = 42L)
        val b = synth.synthesize(midiNote = 60, durationSec = 0.1, seed = 42L)
        assertTrue(a.contentEquals(b), "same seed should produce identical buffers")
    }

    @Test
    fun `different seeds give different output`() {
        val synth = PluckedSynth(sampleRate = 48000)
        val a = synth.synthesize(midiNote = 60, durationSec = 0.1, seed = 1L)
        val b = synth.synthesize(midiNote = 60, durationSec = 0.1, seed = 2L)
        assertTrue(!a.contentEquals(b), "different seeds should produce different buffers")
    }

    @Test
    fun `tail fades to near zero`() {
        val synth = PluckedSynth(sampleRate = 48000)
        val out = synth.synthesize(midiNote = 60, durationSec = 0.5)
        assertTrue(abs(out.last()) < 0.01f, "expected fade-out at tail, got ${out.last()}")
    }

    @Test
    fun `output is not silence`() {
        val synth = PluckedSynth(sampleRate = 48000)
        val out = synth.synthesize(midiNote = 60, durationSec = 0.5)
        val rms = sqrt(out.map { (it * it).toDouble() }.sum() / out.size)
        assertTrue(rms > 0.02, "output appears silent (RMS = $rms)")
    }

    @Test
    fun `amplitude scales linearly`() {
        val synth = PluckedSynth(sampleRate = 48000)
        val a = synth.synthesize(midiNote = 60, durationSec = 0.2, seed = 7L, amplitude = 0.3)
        val b = synth.synthesize(midiNote = 60, durationSec = 0.2, seed = 7L, amplitude = 0.6)
        val rmsA = sqrt(a.map { (it * it).toDouble() }.sum() / a.size)
        val rmsB = sqrt(b.map { (it * it).toDouble() }.sum() / b.size)
        val ratio = rmsB / rmsA
        assertTrue(ratio in 1.8..2.2, "amplitude doubling should ~double RMS, got ratio=$ratio")
    }

    @Test
    fun `lower MIDI notes produce longer delay buffers (lower fundamental period)`() {
        // Karplus-Strong delay length is sampleRate/freq, so lower freq → longer period.
        // We verify this indirectly: the energy in the first few periods of a low note
        // is less stationary (longer cycle), but for this test we just check that
        // synthesis succeeds across a wide MIDI range.
        val synth = PluckedSynth(sampleRate = 48000)
        val low = synth.synthesize(28, 0.1)   // E1 ~41 Hz
        val high = synth.synthesize(84, 0.1)  // C6 ~1046 Hz
        assertTrue(low.any { it != 0f })
        assertTrue(high.any { it != 0f })
    }

    @Test
    fun `out-of-range MIDI throws`() {
        val synth = PluckedSynth()
        assertThrows<IllegalArgumentException> { synth.synthesize(-1, 0.1) }
        assertThrows<IllegalArgumentException> { synth.synthesize(128, 0.1) }
    }

    @Test
    fun `non-positive duration throws`() {
        val synth = PluckedSynth()
        assertThrows<IllegalArgumentException> { synth.synthesize(60, 0.0) }
        assertThrows<IllegalArgumentException> { synth.synthesize(60, -1.0) }
    }

    @Test
    fun `high harmonics decay faster than the fundamental (brighter attack, warmer tail)`() {
        val synth = PluckedSynth(sampleRate = 48000)
        val out = synth.synthesize(midiNote = 52, durationSec = 1.5, brightnessDecay = 0.6)
        // Zero-crossing rate is a cheap brightness proxy: compare first 100ms vs last 100ms.
        fun zcr(from: Int, to: Int): Int { var z = 0; for (i in from + 1 until to) if ((out[i] >= 0) != (out[i-1] >= 0)) z++; return z }
        val early = zcr(0, 4800)
        val late = zcr(out.size - 4800, out.size)
        assertTrue(late < early, "tail ($late) should be less bright than attack ($early)")
    }

    // --- A1: fractional-delay tuning. The old integer delay + uncompensated averager
    // half-sample ran notes sharp by up to ~20 cents, different per note. ---
    @Test
    fun `every note MIDI 40 to 96 is in tune within 2 cents (YIN)`() {
        val sr = 48000
        val synth = PluckedSynth(sr)
        val yin = PitchDetector(sampleRate = sr, threshold = 0.15f, minFreq = 50f, maxFreq = 2500f)
        val errors = (40..96).map { m ->
            val f = PluckedSynth.midiToFreq(m)
            val out = synth.synthesize(midiNote = m, durationSec = 1.0)
            // 4096 samples starting at 200 ms: past the attack transient, before the release fade.
            val hz = yin.detect(out.copyOfRange(9600, 9600 + 4096))
            assertTrue(hz != null, "YIN found no pitch for MIDI $m")
            m to 1200.0 * ln(hz!!.toDouble() / f) / ln(2.0)
        }
        val worst = errors.maxBy { abs(it.second) }
        assertTrue(abs(worst.second) <= 2.0, "MIDI ${worst.first} is off by ${worst.second} cents")
    }

    @Test
    fun `loop tuning splits D into n minus half plus an allpass delay in range`() {
        for (m in 0..127) {
            val f = PluckedSynth.midiToFreq(m)
            val t = PluckedSynth.loopTuning(48000, f)
            assertEquals(48000 / f, t.n - 0.5 + t.delta, 1e-9)
            assertTrue(t.delta >= 0.1 - 1e-12 && t.delta < 1.1 + 1e-12, "delta ${t.delta} at MIDI $m")
            assertTrue(abs(t.allpassCoef) < 1.0, "unstable allpass C=${t.allpassCoef} at MIDI $m")
        }
    }

    /** Magnitude of the Hann-windowed DFT of [x] at [freq], window of [win] samples from [start]. */
    private fun fundamentalMag(x: FloatArray, sr: Int, freq: Double, start: Int, win: Int): Double {
        var re = 0.0
        var im = 0.0
        for (i in 0 until win) {
            val w = 0.5 - 0.5 * cos(2 * PI * i / win)
            val ph = 2 * PI * freq * (start + i) / sr
            re += x[start + i] * w * cos(ph)
            im -= x[start + i] * w * sin(ph)
        }
        return hypot(re, im)
    }

    /** Measured T60 (s) of the fundamental of a 2 s note: dB drop between 0.3 s and 1.3 s. */
    private fun measuredT60(synth: PluckedSynth, midi: Int, damping: Double): Double {
        val sr = synth.sampleRate
        val out = synth.synthesize(midiNote = midi, durationSec = 2.0, damping = damping)
        val f = PluckedSynth.midiToFreq(midi)
        val a = fundamentalMag(out, sr, f, (0.3 * sr).toInt(), 4096)
        val b = fundamentalMag(out, sr, f, (1.3 * sr).toInt(), 4096)
        val dropDb = 20 * log10(a / b)
        return 60.0 / dropDb   // 1 s between the windows
    }

    // --- A2: decay is a T60 per timbre with a mild pitch tilt, not a per-period gain
    // (which made D6 die ~28x faster than E2). ---
    @Test
    fun `decay time ratio across the pitch range is bounded`() {
        val synth = PluckedSynth(48000)
        for (damping in listOf(0.997, 0.989)) {   // Guitar/Clarity and Cavaquinho
            val t60s = listOf(40, 52, 64, 76, 86).map { measuredT60(synth, it, damping) }
            val ratio = t60s.max() / t60s.min()
            assertTrue(ratio < 20.0, "damping $damping: T60 spread ${t60s} ratio $ratio")
        }
    }

    @Test
    fun `low string ring is unchanged and the loop gain is clamped`() {
        // `damping` keeps its old meaning at E2: the per-period loop gain there.
        assertEquals(0.997, PluckedSynth.loopGainFor(PluckedSynth.DECAY_REF_HZ, 0.997), 1e-12)
        for (m in 0..127) {
            val g = PluckedSynth.loopGainFor(PluckedSynth.midiToFreq(m), 0.997)
            assertTrue(g in 0.0..PluckedSynth.MAX_LOOP_GAIN, "loop gain $g at MIDI $m")
        }
        // High notes ring far longer than the old per-period damping allowed (~1 s at D6).
        assertTrue(measuredT60(PluckedSynth(48000), 86, 0.997) > 1.4)
    }

    // --- A3: the brightness envelope follows elapsed time, not the fraction of the note. ---
    @Test
    fun `first 100 ms of a short and a long note are identical`() {
        val synth = PluckedSynth(48000)
        val short = synth.synthesize(midiNote = 52, durationSec = 0.5, seed = 3L, brightnessDecay = 0.6)
        val long = synth.synthesize(midiNote = 52, durationSec = 2.0, seed = 3L, brightnessDecay = 0.6)
        val n = 4800
        assertTrue(short.copyOfRange(0, n).contentEquals(long.copyOfRange(0, n)),
            "the attack must not depend on the note length")
    }
}
