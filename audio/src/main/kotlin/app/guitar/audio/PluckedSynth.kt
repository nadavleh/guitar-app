package app.guitar.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Karplus-Strong plucked-string synthesis.
 *
 * Classical algorithm: initialize a delay-line buffer of length n with shaped noise; on each
 * sample, output the head value then replace it with a lowpass-filtered (running 2-tap
 * average → fractional-delay allpass × loop gain) version of itself and the next sample.
 * - n plus the allpass delay δ set the fundamental exactly (see [loopTuning]).
 * - The 2-tap average is a 1st-order lowpass — it makes higher harmonics decay faster
 *   than the fundamental, giving the characteristic plucked-string sound.
 * - The loop gain (<1.0) makes the whole tone decay; it is derived per pitch from a T60
 *   (see [loopGainFor]) so high notes no longer die almost at once.
 *
 * Pure Kotlin / no Android API → unit-testable on the JVM.
 */
class PluckedSynth(val sampleRate: Int = 48000) {

    fun synthesize(
        midiNote: Int,
        durationSec: Double,
        seed: Long = 1L,
        damping: Double = 0.997,
        amplitude: Double = 0.6,
        brightnessDecay: Double = 1.0,
        brightnessTauSec: Double = DEFAULT_BRIGHTNESS_TAU_SEC,
    ): FloatArray {
        require(midiNote in 0..127) { "MIDI note must be 0..127, got $midiNote" }
        return synthesizeFrequency(midiToFreq(midiNote), durationSec, seed, damping, amplitude, brightnessDecay, brightnessTauSec)
    }

    /** Synthesize a plucked tone at an arbitrary frequency. Lets the tuner play a reference
     *  pitch under a custom A4 reference without going through MIDI rounding. */
    fun synthesizeFrequency(
        freqHz: Double,
        durationSec: Double,
        seed: Long = 1L,
        damping: Double = 0.997,
        amplitude: Double = 0.6,
        brightnessDecay: Double = 1.0,
        brightnessTauSec: Double = DEFAULT_BRIGHTNESS_TAU_SEC,
    ): FloatArray {
        require(freqHz > 0.0) { "freq must be > 0, got $freqHz" }
        require(durationSec > 0.0) { "duration must be positive, got $durationSec" }
        require(damping in 0.0..1.0) { "damping must be in 0..1, got $damping" }

        // Fractional-delay tuning (A1). The loop writes 0.5·(x[k−n] + x[k−n+1]), whose delay
        // is n − 0.5 samples at every frequency (linear phase); a first-order allpass in the
        // loop supplies the remaining fraction δ so the total loop delay is exactly
        // D = sampleRate / freq. The old integer-rounded n (and the uncompensated half-sample
        // of the averager) left notes sharp by up to ~20 cents, different per note.
        val tuning = loopTuning(sampleRate, freqHz)
        val n = tuning.n
        val apC = tuning.allpassCoef
        // Decay as a T60 (A2): `damping` is read as the per-period loop gain at the
        // reference pitch (E2), which keeps the low-string ring unchanged; every other pitch
        // gets the per-period gain that gives the same T60 with a mild f^−0.3 tilt, instead
        // of the same per-period gain (which made D6 die ~14× faster than E2).
        val loopGain = loopGainFor(freqHz, damping)
        // --- Excitation: shaped noise for more realistic plucked harmonics ---
        val rng = Random(seed)
        val raw = DoubleArray(n) { rng.nextDouble() * 2.0 - 1.0 }
        // Pluck-position comb: a string plucked ~1/4 along its length has the 4th harmonic
        // (and its multiples) suppressed. Subtracting a delayed copy carves those notches,
        // giving a more natural harmonic balance than raw white noise.
        val pluck = (n / 4).coerceAtLeast(1)
        val buf = DoubleArray(n)
        var warm = 0.0
        val warmCoef = 0.55   // one-pole lowpass on the excitation → warmer, less fizzy attack
        var maxAbs = 1e-9
        for (i in 0 until n) {
            val combed = raw[i] - 0.9 * raw[(i - pluck + n) % n]
            warm = warmCoef * combed + (1.0 - warmCoef) * warm
            buf[i] = warm
            val a = abs(warm)
            if (a > maxAbs) maxAbs = a
        }
        // Normalize excitation to unit peak so output respects the ±amplitude bound exactly.
        val norm = 1.0 / maxAbs
        for (i in 0 until n) buf[i] *= norm

        // --- Karplus-Strong delay loop ---
        // Extra one-pole lowpass on top of the classic KS output: its smoothing coefficient
        // (`extra`) falls from 1 toward brightnessDecay with time constant brightnessTauSec
        // when brightnessDecay < 1.0, so high harmonics die faster than the fundamental
        // (bright attack, warmer tail). At brightnessDecay = 1.0, `extra` is always 1.0,
        // so `lp = cur` (no extra smoothing).
        //
        // Body: blend in a low-passed copy for more bottom end. A convex mix of two
        // signals each within [-1, 1] stays within [-1, 1], so the amplitude bound and
        // amplitude-linearity both hold (the shape is independent of `amplitude`).
        val numSamples = (sampleRate * durationSec).toInt().coerceAtLeast(1)
        val output = FloatArray(numSamples)
        var idx = 0
        var lp = 0.0
        var body = 0.0
        val bodyCoef = 0.12   // one-pole lowpass cutoff for the body component (lower = deeper)
        val bodyMix = 0.32    // how much low-passed body to blend in
        val bright = brightnessDecay.coerceIn(0.0, 1.0)
        // Brightness envelope driven by elapsed time (A3), not by fraction of the note, so
        // the same pluck darkens the same way whatever its length or the looper tempo.
        val brightDecayPerSample = exp(-1.0 / (sampleRate * brightnessTauSec.coerceAtLeast(1e-3)))
        var brightEnv = 1.0   // exp(−t/τ), advanced by one multiply per sample
        var apIn = 0.0
        var apOut = 0.0
        for (i in 0 until numSamples) {
            val nextIdx = if (idx + 1 == n) 0 else idx + 1
            val cur = buf[idx]
            val nxt = buf[nextIdx]
            // extra = bright + (1 − bright)·exp(−t/τ): starts at 1 (no smoothing), settles at `bright`.
            val extra = bright + (1.0 - bright) * brightEnv
            brightEnv *= brightDecayPerSample
            lp = extra * cur + (1.0 - extra) * lp
            val avg = 0.5 * (cur + nxt)
            val ap = apC * avg + apIn - apC * apOut   // first-order allpass: fractional delay δ
            apIn = avg
            apOut = ap
            buf[idx] = loopGain * ap
            idx = nextIdx
            body = bodyCoef * lp + (1.0 - bodyCoef) * body
            output[i] = (amplitude * ((1.0 - bodyMix) * lp + bodyMix * body)).toFloat()
        }

        // Release fade-out so the note ends silently. A long (up to 350 ms, or 30% of
        // the note if shorter) SMOOTHSTEP ramp — the old 50 ms linear fade cut the
        // still-ringing string audibly short; this tapers it like a natural decay.
        // For loop index i: 0 maps to the very last sample (mult = 0), fadeSamples-1
        // maps to the first sample of the fade region (mult ≈ 1).
        val fadeSamples = minOf((sampleRate * 0.35).toInt(), (numSamples * 3) / 10).coerceAtLeast(1)
        for (i in 0 until fadeSamples) {
            val t = i.toFloat() / fadeSamples
            output[numSamples - 1 - i] *= t * t * (3f - 2f * t)   // smoothstep: no corner at either end
        }
        return output
    }

    /** Integer part [n] of the delay line and the loop allpass coefficient. */
    data class LoopTuning(val n: Int, val delta: Double, val allpassCoef: Double)

    companion object {
        fun midiToFreq(midiNote: Int): Double = 440.0 * 2.0.pow((midiNote - 69) / 12.0)

        /** Time constant (s) of the brightness envelope when the caller gives none. */
        const val DEFAULT_BRIGHTNESS_TAU_SEC = 0.5
        /** Pitch at which `damping` keeps its old meaning (per-period loop gain): E2. */
        const val DECAY_REF_HZ = 82.40689
        /** T60 ∝ f^−TILT: higher strings ring somewhat shorter, as on a real guitar. */
        const val DECAY_PITCH_TILT = 0.3
        /** Upper bound on the per-period loop gain (stability / no endless ring). */
        const val MAX_LOOP_GAIN = 0.9995
        /** Allowed range of the allpass fractional delay δ (keeps C well inside (−1, 1)). */
        private const val DELTA_MIN = 0.1

        /**
         * Splits the loop delay D = sampleRate/freq into the delay line length n and the
         * allpass delay δ, with D = n − 0.5 + δ (the averager contributes −0.5 relative to n,
         * since it averages taps n and n−1) and δ in [0.1, 1.1). The coefficient is the exact
         * phase-delay solution at the fundamental ω: C = sin((1−δ)ω/2) / sin((1+δ)ω/2),
         * which matches the low-frequency (1−δ)/(1+δ) for low notes and stays within a
         * fraction of a cent up to the top of the range.
         */
        fun loopTuning(sampleRate: Int, freqHz: Double): LoopTuning {
            val d = sampleRate / freqHz
            val n = floor(d + 0.5 - DELTA_MIN).toInt().coerceAtLeast(2)
            val delta = d + 0.5 - n
            val w = 2.0 * PI * freqHz / sampleRate
            val c = sin((1.0 - delta) * w / 2.0) / sin((1.0 + delta) * w / 2.0)
            return LoopTuning(n, delta, c)
        }

        /** T60 (s) at the reference pitch implied by a per-period loop gain [damping]. */
        fun t60AtReference(damping: Double): Double =
            if (damping >= 1.0) Double.POSITIVE_INFINITY
            else if (damping <= 0.0) 0.0
            else -3.0 / (DECAY_REF_HZ * log10(damping))

        /** Per-period loop gain at [freqHz]: d = 10^(−3 / (f · T60(f))), T60(f) = T60ref·(f/fref)^−0.3, clamped. */
        fun loopGainFor(freqHz: Double, damping: Double): Double {
            val t60Ref = t60AtReference(damping)
            if (t60Ref == 0.0) return 0.0
            if (t60Ref.isInfinite()) return MAX_LOOP_GAIN
            val t60 = t60Ref * (freqHz / DECAY_REF_HZ).pow(-DECAY_PITCH_TILT)
            return 10.0.pow(-3.0 / (freqHz * t60)).coerceAtMost(MAX_LOOP_GAIN)
        }
    }
}
