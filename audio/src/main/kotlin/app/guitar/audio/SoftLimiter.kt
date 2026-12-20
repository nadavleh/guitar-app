package app.guitar.audio

import kotlin.math.abs
import kotlin.math.exp

/** Look-ahead peak limiter on the stereo bus. The signal runs through a short delay
 *  line ([latencyFrames], ~[lookaheadMs]) while the gain is computed from the samples
 *  entering it, so the gain can ramp down over the look-ahead window and reach the
 *  level a peak needs exactly when that peak leaves the delay — no instant gain step,
 *  so drum transients over a chord are no longer distorted. A slow release lets the
 *  gain recover afterwards. A final safety clamp still guarantees |out| <= [ceiling].
 *  Pure — no Android API.
 *
 *  [lookaheadMs] = 0 gives the old zero-latency instant-attack limiter. */
class SoftLimiter(
    sampleRate: Int,
    private val ceiling: Float = 0.944f,   // -0.5 dBFS
    releaseMs: Double = 80.0,
    lookaheadMs: Double = DEFAULT_LOOKAHEAD_MS,
) {
    /** Frames every sample is delayed by. */
    val latencyFrames: Int = (sampleRate * lookaheadMs / 1000.0).toInt().coerceAtLeast(0)

    private var gain = 1f
    private val releaseCoef = exp(-1.0 / (sampleRate * releaseMs / 1000.0)).toFloat()

    // Delay line (ring) for L/R: reading the slot before overwriting it yields the sample
    // written exactly [latencyFrames] steps ago.
    private val dSize = latencyFrames.coerceAtLeast(1)
    private val dl = FloatArray(dSize)
    private val dr = FloatArray(dSize)
    private var wd = 0

    // Target gains of the latencyFrames + 1 newest inputs (the samples in the line plus
    // the one leaving it), and a monotonic deque of their ring indices for the sliding-
    // window minimum (O(1) amortized per sample).
    private val tSize = latencyFrames + 1
    private val targets = FloatArray(tSize)
    private var wt = 0
    private val dq = IntArray(tSize)
    private var dqHead = 0
    private var dqLen = 0

    // Current attack ramp: gain falls by [attackStep] per sample until it meets the window min.
    private var attackStep = 0f
    private var lastMin = 1f

    /** Consecutive input frames that were exactly zero — once >= [latencyFrames] the
     *  delay line holds only silence, so the output thread may stop running it. */
    private var silentRun = Int.MAX_VALUE

    /** True when the delay line holds no audio (nothing still to come out). */
    val isFlushed: Boolean get() = silentRun >= latencyFrames

    fun process(l: FloatArray, r: FloatArray, count: Int) {
        for (i in 0 until count) {
            var inL = l[i]; var inR = r[i]
            if (!inL.isFinite()) inL = if (inL.isNaN()) 0f else inL
            if (!inR.isFinite()) inR = if (inR.isNaN()) 0f else inR
            silentRun = if (inL == 0f && inR == 0f) (if (silentRun == Int.MAX_VALUE) silentRun else silentRun + 1) else 0
            val peak = maxOf(abs(inL), abs(inR))
            // Target gain that would bring this peak to the ceiling (<=1).
            val target = if (peak > ceiling) ceiling / peak else 1f

            // Delay line: take the leaving sample, store the incoming one.
            val outL: Float; val outR: Float
            if (latencyFrames == 0) { outL = inL; outR = inR } else {
                outL = dl[wd]; outR = dr[wd]
                dl[wd] = inL; dr[wd] = inR
                wd = if (wd + 1 == dSize) 0 else wd + 1
            }

            // Sliding-window min of the targets (the slot being overwritten has expired).
            if (dqLen > 0 && dq[dqHead] == wt) { dqHead = (dqHead + 1) % tSize; dqLen-- }
            targets[wt] = target
            while (dqLen > 0 && targets[dq[(dqHead + dqLen - 1) % tSize]] >= target) dqLen--
            dq[(dqHead + dqLen) % tSize] = wt; dqLen++
            val windowMin = targets[dq[dqHead]]
            wt = if (wt + 1 == tSize) 0 else wt + 1

            // Attack: when a lower minimum appears, ramp linearly so the gain reaches it in
            // exactly latencyFrames samples — when that peak leaves the delay line.
            if (windowMin < gain) {
                if (windowMin < lastMin || attackStep <= 0f) {
                    // Never slow an attack already under way: the earlier peak still has
                    // to be met by its own exit time.
                    val step = if (latencyFrames > 0) (gain - windowMin) / latencyFrames else gain - windowMin
                    attackStep = maxOf(attackStep, step)
                }
                gain = maxOf(windowMin, gain - attackStep)
            } else {
                attackStep = 0f
                gain = gain * releaseCoef + windowMin * (1 - releaseCoef)
            }
            lastMin = windowMin

            var sl = outL * gain
            var sr = outR * gain
            // Safety clamp (guarantees the invariant even during release lag).
            sl = if (!sl.isFinite()) 0f else if (sl > ceiling) ceiling else if (sl < -ceiling) -ceiling else sl
            sr = if (!sr.isFinite()) 0f else if (sr > ceiling) ceiling else if (sr < -ceiling) -ceiling else sr
            l[i] = sl; r[i] = sr
        }
    }

    companion object {
        /** 1 ms: enough for a smooth attack on a drum hit, small enough not to be felt. */
        const val DEFAULT_LOOKAHEAD_MS = 1.0
    }
}
