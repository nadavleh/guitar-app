package app.guitar.audio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.random.Random

/**
 * Streaming Karplus-Strong plucked string (A4): the delay line, fractional-delay allpass,
 * brightness lowpass and body filter live in this object and are advanced block by block
 * from [VoiceMixer.mixBlock], so a note is added to the mixer at once — setup is one period
 * of excitation, not a whole-note render — and the steady state allocates nothing.
 *
 * [PluckedSynth.synthesizeFrequency] drains one of these into a buffer, so the streamed and
 * the whole-buffer renders are the same code and bit-identical for the same parameters.
 * See [PluckedSynth] for the algorithm.
 */
class KarplusStrongSource(
    sampleRate: Int,
    freqHz: Double,
    durationSec: Double,
    seed: Long = 1L,
    damping: Double = 0.997,
    private val amplitude: Double = 0.6,
    brightnessDecay: Double = 1.0,
    brightnessTauSec: Double = PluckedSynth.DEFAULT_BRIGHTNESS_TAU_SEC,
) : VoiceSource {

    /** Total length of the note in frames (its release fade ends on the last one). */
    val numSamples: Int

    private val n: Int
    private val apC: Double
    private val loopGain: Double
    private val buf: DoubleArray
    private val bright: Double
    private val brightDecayPerSample: Double
    private val fadeSamples: Int

    // Loop / filter state, carried across render calls.
    private var pos = 0
    private var idx = 0
    private var lp = 0.0
    private var body = 0.0
    private var brightEnv = 1.0   // exp(−t/τ), advanced by one multiply per sample
    private var apIn = 0.0
    private var apOut = 0.0

    init {
        require(freqHz > 0.0) { "freq must be > 0, got $freqHz" }
        require(durationSec > 0.0) { "duration must be positive, got $durationSec" }
        require(damping in 0.0..1.0) { "damping must be in 0..1, got $damping" }

        // Fractional-delay tuning (A1): loop delay D = sampleRate / freq exactly.
        val tuning = PluckedSynth.loopTuning(sampleRate, freqHz)
        n = tuning.n
        apC = tuning.allpassCoef
        // Decay as a T60 (A2).
        loopGain = PluckedSynth.loopGainFor(freqHz, damping)

        // --- Excitation: shaped noise for more realistic plucked harmonics ---
        val rng = Random(seed)
        val raw = DoubleArray(n) { rng.nextDouble() * 2.0 - 1.0 }
        // Pluck-position comb: a string plucked ~1/4 along its length has the 4th harmonic
        // (and its multiples) suppressed. Subtracting a delayed copy carves those notches.
        val pluck = (n / 4).coerceAtLeast(1)
        buf = DoubleArray(n)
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

        numSamples = (sampleRate * durationSec).toInt().coerceAtLeast(1)
        bright = brightnessDecay.coerceIn(0.0, 1.0)
        // Brightness envelope driven by elapsed time (A3), not by fraction of the note.
        brightDecayPerSample = exp(-1.0 / (sampleRate * brightnessTauSec.coerceAtLeast(1e-3)))
        // Release fade: up to 350 ms, or 30% of the note if shorter (smoothstep).
        fadeSamples = minOf((sampleRate * 0.35).toInt(), (numSamples * 3) / 10).coerceAtLeast(1)
    }

    override val isFinished: Boolean get() = pos >= numSamples

    override fun render(out: FloatArray, count: Int): Int {
        val todo = minOf(count, numSamples - pos)
        if (todo <= 0) return 0
        // Locals for the hot loop; written back at the end.
        var idx = idx; var lp = lp; var body = body; var brightEnv = brightEnv
        var apIn = apIn; var apOut = apOut
        val n = n; val buf = buf; val apC = apC; val loopGain = loopGain
        val bright = bright; val decay = brightDecayPerSample; val amplitude = amplitude
        val bodyCoef = BODY_COEF; val bodyMix = BODY_MIX
        for (k in 0 until todo) {
            val nextIdx = if (idx + 1 == n) 0 else idx + 1
            val cur = buf[idx]
            val nxt = buf[nextIdx]
            // extra = bright + (1 − bright)·exp(−t/τ): starts at 1 (no smoothing), settles at `bright`.
            val extra = bright + (1.0 - bright) * brightEnv
            brightEnv *= decay
            lp = extra * cur + (1.0 - extra) * lp
            val avg = 0.5 * (cur + nxt)
            val ap = apC * avg + apIn - apC * apOut   // first-order allpass: fractional delay δ
            apIn = avg
            apOut = ap
            buf[idx] = loopGain * ap
            idx = nextIdx
            body = bodyCoef * lp + (1.0 - bodyCoef) * body
            out[k] = (amplitude * ((1.0 - bodyMix) * lp + bodyMix * body)).toFloat()
        }
        // Release fade over the last [fadeSamples] frames of the note. Index from the end:
        // 0 = the very last sample (mult = 0), fadeSamples-1 = the first faded one (≈ 1).
        val fadeStart = numSamples - fadeSamples
        val end = pos + todo
        if (end > fadeStart) {
            for (f in maxOf(pos, fadeStart) until end) {
                val t = (numSamples - 1 - f).toFloat() / fadeSamples
                out[f - pos] *=t * t * (3f - 2f * t)   // smoothstep: no corner at either end
            }
        }
        this.idx = idx; this.lp = lp; this.body = body; this.brightEnv = brightEnv
        this.apIn = apIn; this.apOut = apOut
        pos = end
        return todo
    }

    companion object {
        /** One-pole lowpass cutoff for the body component (lower = deeper). */
        private const val BODY_COEF = 0.12
        /** How much low-passed body to blend in. A convex mix keeps the ±amplitude bound. */
        private const val BODY_MIX = 0.32
    }
}
