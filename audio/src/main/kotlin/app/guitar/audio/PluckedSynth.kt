package app.guitar.audio

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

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
        // The whole-buffer render drains the streaming voice (A4), so the two can never
        // diverge: the mixer plays the very same samples block by block.
        val src = source(freqHz, durationSec, seed, damping, amplitude, brightnessDecay, brightnessTauSec)
        val output = FloatArray(src.numSamples)
        src.render(output, output.size)
        return output
    }

    /** A streaming voice for [midiNote] that the mixer renders block by block (A4): no
     *  whole-note buffer, so it can be queued at once. Same samples as [synthesize]. */
    fun noteSource(
        midiNote: Int,
        durationSec: Double,
        seed: Long = 1L,
        damping: Double = 0.997,
        amplitude: Double = 0.6,
        brightnessDecay: Double = 1.0,
        brightnessTauSec: Double = DEFAULT_BRIGHTNESS_TAU_SEC,
    ): KarplusStrongSource {
        require(midiNote in 0..127) { "MIDI note must be 0..127, got $midiNote" }
        return source(midiToFreq(midiNote), durationSec, seed, damping, amplitude, brightnessDecay, brightnessTauSec)
    }

    /** A streaming voice at an arbitrary frequency. Same samples as [synthesizeFrequency]. */
    fun source(
        freqHz: Double,
        durationSec: Double,
        seed: Long = 1L,
        damping: Double = 0.997,
        amplitude: Double = 0.6,
        brightnessDecay: Double = 1.0,
        brightnessTauSec: Double = DEFAULT_BRIGHTNESS_TAU_SEC,
    ): KarplusStrongSource = KarplusStrongSource(
        sampleRate, freqHz, durationSec, seed, damping, amplitude, brightnessDecay, brightnessTauSec,
    )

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
