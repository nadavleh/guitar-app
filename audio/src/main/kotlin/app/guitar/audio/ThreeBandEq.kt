package app.guitar.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Per-sound EQ gains in dB, each in [-12, 12]. 0 = flat. */
data class EqSettings(val bassDb: Float = 0f, val midDb: Float = 0f, val trebleDb: Float = 0f)

/** One RBJ biquad (Direct Form I), mono state. Coeffs are stored already divided by a0. */
private class Biquad {
    private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0; private var a1 = 0.0; private var a2 = 0.0
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

    fun reset() { x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0 }

    fun process(x: Float): Float {
        val xd = x.toDouble()
        val y = b0 * xd + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = xd; y2 = y1; y1 = y
        return y.toFloat()
    }

    fun copyCoeffsFrom(o: Biquad) { b0 = o.b0; b1 = o.b1; b2 = o.b2; a1 = o.a1; a2 = o.a2 }

    private fun set(b0n: Double, b1n: Double, b2n: Double, a0: Double, a1n: Double, a2n: Double) {
        b0 = b0n / a0; b1 = b1n / a0; b2 = b2n / a0; a1 = a1n / a0; a2 = a2n / a0
    }

    fun lowShelf(fc: Double, sr: Int, gainDb: Double) {
        val A = 10.0.pow(gainDb / 40.0); val w0 = 2 * PI * fc / sr
        val cw = cos(w0); val alpha = sin(w0) / 2.0 * sqrt(2.0); val ta = 2 * sqrt(A) * alpha
        set(
            A * ((A + 1) - (A - 1) * cw + ta),
            2 * A * ((A - 1) - (A + 1) * cw),
            A * ((A + 1) - (A - 1) * cw - ta),
            (A + 1) + (A - 1) * cw + ta,
            -2 * ((A - 1) + (A + 1) * cw),
            (A + 1) + (A - 1) * cw - ta,
        )
    }

    fun highShelf(fc: Double, sr: Int, gainDb: Double) {
        val A = 10.0.pow(gainDb / 40.0); val w0 = 2 * PI * fc / sr
        val cw = cos(w0); val alpha = sin(w0) / 2.0 * sqrt(2.0); val ta = 2 * sqrt(A) * alpha
        set(
            A * ((A + 1) + (A - 1) * cw + ta),
            -2 * A * ((A - 1) + (A + 1) * cw),
            A * ((A + 1) + (A - 1) * cw - ta),
            (A + 1) - (A - 1) * cw + ta,
            2 * ((A - 1) - (A + 1) * cw),
            (A + 1) - (A - 1) * cw - ta,
        )
    }

    fun peaking(fc: Double, sr: Int, q: Double, gainDb: Double) {
        val A = 10.0.pow(gainDb / 40.0); val w0 = 2 * PI * fc / sr
        val cw = cos(w0); val alpha = sin(w0) / (2 * q)
        set(1 + alpha * A, -2 * cw, 1 - alpha * A, 1 + alpha / A, -2 * cw, 1 - alpha / A)
    }
}

/**
 * Stereo 3-band tone EQ: low shelf @120 Hz, mid peak @700 Hz (Q≈0.9), high shelf @3500 Hz.
 * Gains in dB (±12). When all three gains are 0 it bypasses — [process] leaves the input
 * untouched (exact passthrough), and no filter state accumulates. Pure Kotlin.
 *
 * Gain changes are smoothed: [setGainsDb] only sets a target, and [process] walks the
 * applied gains to it linearly over [SMOOTH_MS], recomputing the coefficients every
 * [SUB_BLOCK] frames — a dragged slider no longer zippers.
 */
class ThreeBandEq(private val sampleRate: Int) {
    companion object {
        private const val BASS_HZ = 120.0; private const val MID_HZ = 700.0
        private const val MID_Q = 0.9; private const val TREBLE_HZ = 3500.0
        /** Time to glide from the old gains to new ones. */
        const val SMOOTH_MS = 20.0
        /** Coefficient-update granularity (frames). */
        const val SUB_BLOCK = 16
    }
    private val chainL = arrayOf(Biquad(), Biquad(), Biquad())   // bass, mid, treble
    private val chainR = arrayOf(Biquad(), Biquad(), Biquad())
    private val cur = FloatArray(3)        // gains currently applied
    private val tgt = FloatArray(3)        // gains asked for
    private val step = FloatArray(3)       // per-sub-block change
    private var stepsLeft = 0
    private val rampSteps = (sampleRate * SMOOTH_MS / 1000.0 / SUB_BLOCK).toInt().coerceAtLeast(1)
    private var active = false

    fun setGainsDb(bass: Float, mid: Float, treble: Float) {
        tgt[0] = bass; tgt[1] = mid; tgt[2] = treble
        val any = bass != 0f || mid != 0f || treble != 0f
        if (!active) {
            if (!any) return
            // Waking from bypass: start flat (identity) with clean state, then glide.
            cur.fill(0f)
            chainL.forEach { it.reset() }; chainR.forEach { it.reset() }
            active = true
            applyCoeffs()
        }
        for (b in 0..2) step[b] = (tgt[b] - cur[b]) / rampSteps
        stepsLeft = rampSteps
    }

    private fun applyCoeffs() {
        chainL[0].lowShelf(BASS_HZ, sampleRate, cur[0].toDouble())
        chainL[1].peaking(MID_HZ, sampleRate, MID_Q, cur[1].toDouble())
        chainL[2].highShelf(TREBLE_HZ, sampleRate, cur[2].toDouble())
        for (b in 0..2) chainR[b].copyCoeffsFrom(chainL[b])
    }

    fun process(l: FloatArray, r: FloatArray, count: Int) {
        if (!active) return
        var i = 0
        while (i < count) {
            if (stepsLeft > 0) {
                stepsLeft--
                if (stepsLeft == 0) { for (b in 0..2) cur[b] = tgt[b] } else { for (b in 0..2) cur[b] += step[b] }
                applyCoeffs()
                if (stepsLeft == 0 && cur[0] == 0f && cur[1] == 0f && cur[2] == 0f) {
                    // Glided back to flat: the filters are identity now, so bypass exactly.
                    active = false
                    return
                }
            }
            val end = minOf(count, i + SUB_BLOCK)
            while (i < end) {
                var vl = l[i]; var vr = r[i]
                for (b in 0..2) { vl = chainL[b].process(vl); vr = chainR[b].process(vr) }
                l[i] = vl; r[i] = vr
                i++
            }
        }
    }
}

/**
 * Phone-speaker bass compensation: a stereo low shelf at [SHELF_HZ] (+[GAIN_DB] dB),
 * switched on only while sound goes out of the phone's own speaker. The corner sits
 * well above the EQ's 120 Hz bass band on purpose — a phone speaker barely moves air
 * below ~200 Hz, so lifting 250 Hz and down is what makes the low strings audible
 * there. Off = exact passthrough, no filter state kept.
 */
class SpeakerBassBoost(private val sampleRate: Int) {
    companion object { const val SHELF_HZ = 250.0; const val GAIN_DB = 6.0 }
    private val l = Biquad().apply { lowShelf(SHELF_HZ, sampleRate, GAIN_DB) }
    private val r = Biquad().apply { lowShelf(SHELF_HZ, sampleRate, GAIN_DB) }
    var enabled = false
        set(v) { if (v && !field) { l.reset(); r.reset() }; field = v }

    fun process(outL: FloatArray, outR: FloatArray, count: Int) {
        if (!enabled) return
        for (i in 0 until count) { outL[i] = l.process(outL[i]); outR[i] = r.process(outR[i]) }
    }
}
