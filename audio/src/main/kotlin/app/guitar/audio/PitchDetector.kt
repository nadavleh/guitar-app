package app.guitar.audio

/**
 * YIN pitch detection (de Cheveigné & Kawahara, 2002).
 *
 * Pure-Kotlin, no Android dependencies, so it can be unit-tested. Given a
 * window of mono PCM samples normalized to [-1, 1], returns the fundamental
 * frequency in Hz, or null when no confident pitch is found.
 *
 * Tuned for monophonic guitar / voice in the 50-1500 Hz range. For low E2
 * (~82 Hz) at 44.1 kHz the window must contain at least one full period
 * (~535 samples) — 2048 samples is a comfortable default.
 *
 * @param sampleRate sample rate of the input buffer
 * @param threshold YIN absolute threshold. Below this value of the CMNDF a
 *   tau is considered a pitch candidate. 0.10-0.15 is typical for guitar.
 * @param minFreq lowest detectable frequency (caps maximum tau)
 * @param maxFreq highest detectable frequency (sets minimum tau)
 */
class PitchDetector(
    val sampleRate: Int = 44100,
    val threshold: Float = 0.15f,
    val minFreq: Float = 50f,
    val maxFreq: Float = 1500f,
) {
    /**
     * Returns the detected fundamental in Hz, or null if no confident pitch.
     *
     * The buffer is consumed read-only; safe to share between threads.
     */
    fun detect(samples: FloatArray): Float? {
        if (samples.size < 32) return null
        val tauMin = (sampleRate / maxFreq).toInt().coerceAtLeast(2)
        val tauMax = (sampleRate / minFreq).toInt().coerceAtMost(samples.size / 2 - 1)
        if (tauMin >= tauMax) return null

        // Step 1: difference function d(tau) = sum_{j<W} (x[j] - x[j+tau])^2, W = N - tauMax.
        // Expanded: d(tau) = E0 + E(tau) - 2 r(tau), with E0 = sum_{j<W} x[j]^2, E(tau) the
        // energy of x[tau, tau+W) (prefix sums) and r(tau) the cross-correlation of
        // x[0, W) with x, computed by FFT: O(N log N) instead of O(W * tauMax), the same
        // values up to rounding (review F4: ~3 M multiply-adds per call before).
        val diff = FloatArray(tauMax + 1)
        val n = samples.size
        val w = n - tauMax
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + samples[i].toDouble() * samples[i]
        val r = crossCorrelation(samples, w)
        val e0 = prefix[w]
        for (tau in 1..tauMax) {
            val d = e0 + (prefix[tau + w] - prefix[tau]) - 2.0 * r[tau]
            diff[tau] = if (d > 0.0) d.toFloat() else 0f
        }

        // Step 2: cumulative mean normalized difference: d'(tau) = d(tau) / ((1/tau) * sum_{i=1..tau} d(i))
        val cmnd = FloatArray(tauMax + 1)
        cmnd[0] = 1f
        var running = 0f
        for (tau in 1..tauMax) {
            running += diff[tau]
            cmnd[tau] = if (running == 0f) 1f else diff[tau] * tau / running
        }

        // Step 3: absolute threshold — find first tau where d'(tau) < threshold,
        // then walk down to the local minimum.
        var pitchTau = -1
        var tau = tauMin
        while (tau < tauMax) {
            if (cmnd[tau] < threshold) {
                while (tau + 1 < tauMax && cmnd[tau + 1] < cmnd[tau]) tau++
                pitchTau = tau
                break
            }
            tau++
        }
        if (pitchTau == -1) {
            // No tau crossed the threshold — fall back to the global minimum.
            // Reject if the minimum CMNDF is still high (no clear periodicity).
            var minIdx = tauMin
            var minVal = cmnd[tauMin]
            for (t in tauMin + 1..tauMax) {
                if (cmnd[t] < minVal) {
                    minVal = cmnd[t]
                    minIdx = t
                }
            }
            if (minVal > 0.5f) return null
            pitchTau = minIdx
        }

        // Step 4: parabolic interpolation refines the integer tau using nearby CMNDF samples.
        val refined = parabolicInterpolation(cmnd, pitchTau)
        return sampleRate / refined
    }

    /** r[tau] = sum_{j<w} x[j] * x[j+tau] for every tau in [0, n - w], by FFT. The size L
     *  only needs to reach n: x[0, w) is zero-padded, so j + tau < n never wraps. */
    private fun crossCorrelation(x: FloatArray, w: Int): DoubleArray {
        val n = x.size
        var l = 1
        while (l < n) l = l shl 1
        val ar = DoubleArray(l); val ai = DoubleArray(l)
        val br = DoubleArray(l); val bi = DoubleArray(l)
        for (i in 0 until w) ar[i] = x[i].toDouble()
        for (i in 0 until n) br[i] = x[i].toDouble()
        fft(ar, ai, false)
        fft(br, bi, false)
        // conj(A) * B
        for (k in 0 until l) {
            val re = ar[k] * br[k] + ai[k] * bi[k]
            val im = ar[k] * bi[k] - ai[k] * br[k]
            ar[k] = re; ai[k] = im
        }
        fft(ar, ai, true)
        return ar
    }

    /** In-place iterative radix-2 complex FFT; [inverse] also scales by 1/L. */
    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val l = re.size
        var j = 0
        for (i in 1 until l) {
            var bit = l shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= l) {
            val ang = 2.0 * Math.PI / len * (if (inverse) 1 else -1)
            val wr = kotlin.math.cos(ang); val wi = kotlin.math.sin(ang)
            var i = 0
            while (i < l) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) for (i in 0 until l) { re[i] /= l; im[i] /= l }
    }

    /** 3-point parabolic fit around index [t] in [d], returning the sub-sample minimum location. */
    private fun parabolicInterpolation(d: FloatArray, t: Int): Float {
        if (t < 1 || t >= d.size - 1) return t.toFloat()
        val s0 = d[t - 1]
        val s1 = d[t]
        val s2 = d[t + 1]
        val denom = 2f * s1 - s0 - s2
        return if (denom == 0f) t.toFloat()
        else t + 0.5f * (s2 - s0) / denom
    }
}
