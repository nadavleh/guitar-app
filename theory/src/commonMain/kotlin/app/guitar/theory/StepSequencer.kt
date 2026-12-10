package app.guitar.theory

/**
 * The ONE sequencer clock (review C6), shared by the drum looper, the metronome, the
 * Blocks phrase sequencer and the rhythm-phrase looper (and meant for the chord loopers).
 * Mirror of chorect-web `src/theory/stepSequencer.ts`.
 *
 * A sequence is a run of STEPS (a 16th slot, a beat, ...). The [StepSource] decides what a
 * step plays and how long it lasts; this class owns the timeline:
 *
 *  - **Absolute schedule on the audio clock (C4).** Onsets accumulate as exact (fractional)
 *    frames on the audio device's own frame counter, and every event is handed over as an
 *    absolute frame ([SequencerClock.scheduleAt]). No wall clock, no per-step rounding, so
 *    the loop never drifts and wake-up jitter never moves a hit.
 *  - **Horizon lookahead (C2).** Each [pump] queues every step whose earliest event falls
 *    before `now + horizon` (~150 ms), then sleeps until the next step enters the horizon or
 *    the next playhead cue is due. A step's content is read only when it is queued, so a live
 *    cell edit or tempo change lands at most one horizon later — on the next beat.
 *  - **Stall guard (C1).** After a stall (GC pause, throttled tab, frozen process) every step
 *    whose onset is already more than [graceFrames] in the past is SKIPPED: the source still
 *    walks it (so the pattern position stays on the grid) but its events and cues are
 *    dropped, instead of being fired back to back as a burst. A stall longer than
 *    [MAX_SKIP_STEPS] steps resyncs the grid to "now".
 *
 * Pure (no threads, no coroutines library): the platforms supply the clock and run [run]
 * (or call [pump] themselves); tests drive it with a virtual clock.
 */
class StepSequencer<E, C>(
    private val source: StepSource<E, C>,
    val sampleRate: Int,
    horizonSec: Double = DEFAULT_HORIZON_SEC,
    graceSec: Double = DEFAULT_GRACE_SEC,
) {
    /** Steps are queued this far ahead of their (earliest) event. */
    val horizonFrames: Double = horizonSec * sampleRate
    /** A step this late still plays (immediately); a later one is skipped. */
    val graceFrames: Double = graceSec * sampleRate

    /** Exact onset (frames) of the next step not yet queued. */
    var nextOnsetFrame: Double = 0.0
        private set
    /** Index of the next step not yet queued (counts skipped steps too). */
    var nextIndex: Long = 0
        private set
    /** True once the source ended the sequence (a step length ≤ 0). */
    var finished: Boolean = false
        private set
    /** Steps skipped by the stall guard so far (diagnostics + tests). */
    var skippedSteps: Long = 0
        private set

    private class Cue<C>(val frame: Double, val cue: C)
    private val cues = ArrayList<Cue<C>>()   // sorted by frame (stable)

    private var clock: SequencerClock<E>? = null
    private var dropping = false
    private val sink = object : StepSink<E, C> {
        override fun event(frame: Double, event: E) {
            if (dropping) return
            clock?.scheduleAt(javaRound(frame), event)
        }
        override fun cue(frame: Double, cue: C) {
            if (dropping) return
            var i = cues.size
            while (i > 0 && cues[i - 1].frame > frame) i--
            cues.add(i, Cue(frame, cue))
        }
    }

    /** (Re)start the timeline: step 0 sounds at [startFrame]. Pending cues are dropped. */
    fun start(startFrame: Long) {
        nextOnsetFrame = startFrame.toDouble()
        nextIndex = 0
        finished = false
        skippedSteps = 0
        cues.clear()
    }

    /**
     * Queue every step that has entered the horizon, deliver every cue that is due
     * (to [onCue], in frame order), and return the frame to wake at next.
     * Returns [Long.MAX_VALUE] once the sequence has finished and no cue is pending.
     */
    fun pump(clock: SequencerClock<E>, onCue: (C) -> Unit): Long {
        this.clock = clock
        val now = clock.nowFrames().toDouble()
        // C1: steps already past the grace window are walked silently, never burst.
        var skipped = 0
        while (!finished && nextOnsetFrame < now - graceFrames) {
            if (skipped >= MAX_SKIP_STEPS) { nextOnsetFrame = now; break }
            advance(drop = true)
            skipped++
        }
        // C2: queue everything inside the horizon.
        while (!finished && nextOnsetFrame - source.maxEarlyFrames() < now + horizonFrames) {
            advance(drop = false)
        }
        // Playhead cues that are due.
        while (cues.isNotEmpty() && cues[0].frame <= now) onCue(cues.removeAt(0).cue)
        val stepWake = if (finished) Double.MAX_VALUE else nextOnsetFrame - source.maxEarlyFrames() - horizonFrames
        val cueWake = if (cues.isEmpty()) Double.MAX_VALUE else cues[0].frame
        val wake = minOf(stepWake, cueWake)
        return if (wake == Double.MAX_VALUE) Long.MAX_VALUE else kotlin.math.ceil(wake).toLong()
    }

    private fun advance(drop: Boolean) {
        dropping = drop
        val len = try { source.step(nextIndex, nextOnsetFrame, sink) } finally { dropping = false }
        if (drop) skippedSteps++
        if (!(len > 0.0)) { finished = true; return }
        nextOnsetFrame += len
        nextIndex++
    }

    /**
     * Drive the sequence until [isActive] turns false or it finishes: pump, then sleep on
     * the clock until the next wake frame (never longer than [maxSleepSec], so a stop or
     * an edit is noticed promptly even in a sparse pattern).
     */
    suspend fun run(clock: SequencerClock<E>, isActive: () -> Boolean, onCue: (C) -> Unit) {
        val maxSleep = (MAX_SLEEP_SEC * sampleRate).toLong()
        while (isActive()) {
            val wake = pump(clock, onCue)
            if (!isActive()) break
            if (wake == Long.MAX_VALUE) break
            val now = clock.nowFrames()
            clock.sleepUntil(minOf(wake, now + maxSleep).coerceAtLeast(now + 1))
        }
    }

    companion object {
        const val DEFAULT_HORIZON_SEC = 0.15
        const val DEFAULT_GRACE_SEC = 0.025
        const val MAX_SLEEP_SEC = 0.05
        /** A stall longer than this many steps resyncs the grid to now instead of walking it. */
        const val MAX_SKIP_STEPS = 4096
    }
}

/** The audio clock a [StepSequencer] runs on: a monotonically increasing frame counter
 *  plus "play this at that frame". [sleepUntil] only paces the scheduling thread; it
 *  never decides when anything sounds. */
interface SequencerClock<E> {
    fun nowFrames(): Long
    fun scheduleAt(frame: Long, event: E)
    suspend fun sleepUntil(frame: Long)
}

/** What a sequence plays. [step] is called exactly once per step, in order — also for
 *  steps the stall guard skips (whose emissions are dropped), so a source can keep its
 *  own position counters. */
interface StepSource<E, C> {
    /** Emit step [index]'s events and playhead cues (absolute frames, usually
     *  [onsetFrame] + an offset) and return the step's length in frames; a length ≤ 0
     *  ends the sequence. Read live state (tempo, cells) here: it is called only when the
     *  step enters the horizon. */
    fun step(index: Long, onsetFrame: Double, sink: StepSink<E, C>): Double

    /** Upper bound on how far BEFORE its step onset an event may be emitted (swing
     *  anticipation, crescendo pre-roll); the step is queued that much earlier. */
    fun maxEarlyFrames(): Double = 0.0
}

interface StepSink<E, C> {
    /** Play [event] at absolute [frame] (rounded once, here). A frame in the past plays at once. */
    fun event(frame: Double, event: E)
    /** Deliver [cue] (a playhead update) once the clock reaches [frame]. */
    fun cue(frame: Double, cue: C)
}
