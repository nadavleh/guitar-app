package app.guitar.theory

/**
 * Chord loops on the shared [StepSequencer] (review C5). Mirror of chorect-web
 * `src/theory/chordLoop.ts`.
 *
 * The ear-training progression loop, the library preview, the mistake drill, Car mode,
 * the cavaquinho sequence looper and the CAGED guided run used to wait a relative
 * `delay(60_000L / bpm * 4)` per bar: the bar length was truncated to whole ms (140 BPM →
 * 428 ms beats, 0.13 % fast) and every wake-up overshoot accumulated. They now describe
 * their timeline as a run of [ScriptStep]s with EXACT (fractional) frame lengths, and the
 * sequencer places every chord on the audio clock.
 */
object ChordTiming {
    /** Exact frames per beat at [bpm] (no ms truncation). */
    fun beatFrames(bpm: Int, sampleRate: Int): Double = 60.0 * sampleRate / bpm

    /** Exact frames per bar of [beats] beats. */
    fun barFrames(bpm: Int, sampleRate: Int, beats: Int = 4): Double = beats * beatFrames(bpm, sampleRate)

    /** Frames for a whole number of ms (the Car-mode beep spacing). */
    fun msFrames(ms: Int, sampleRate: Int): Double = ms * sampleRate / 1000.0

    /** A chord's sustain: [fraction] of a step [stepFrames] long, at least [minMs]. */
    fun sustainMillis(stepFrames: Double, sampleRate: Int, fraction: Double = 0.9, minMs: Int = 200): Int =
        (stepFrames * 1000.0 / sampleRate * fraction).toInt().coerceAtLeast(minMs)
}

/** One step of a scripted sequence: [events] all sound at the step onset, [cue] (a
 *  playhead update) is delivered when the clock reaches it, and the next step starts
 *  [lengthFrames] later. */
class ScriptStep<out E, out C>(val lengthFrames: Double, val events: List<E>, val cue: C?)

/**
 * A [StepSource] driven by a step function: [next] returns step `index` (read live, when
 * the step enters the horizon) or null to END the sequence. On the end, [endCue] (if any)
 * is delivered at the END of the last step — so an "exercise finished" reaction lands
 * when the last chord's bar is over, not when it starts.
 */
class ScriptSource<E, C>(
    private val endCue: C? = null,
    private val next: (index: Long) -> ScriptStep<E, C>?,
) : StepSource<E, C> {
    override fun step(index: Long, onsetFrame: Double, sink: StepSink<E, C>): Double {
        val s = next(index)
        if (s == null || !(s.lengthFrames > 0.0)) {
            if (endCue != null) sink.cue(onsetFrame, endCue)
            return 0.0
        }
        for (e in s.events) sink.event(onsetFrame, e)
        if (s.cue != null) sink.cue(onsetFrame, s.cue)
        return s.lengthFrames
    }
}

/** Where a Car-mode sequence step sits: a lead-in beep, a bar of a round, or the end. */
sealed class CarStep {
    data class Beep(val k: Int) : CarStep()
    /** [round] is 1-based (as CarMode.revealedSlots expects), [slot] 0-based. */
    data class Bar(val round: Int, val slot: Int) : CarStep()
    object End : CarStep()
}

/** Car-mode exercise timeline: [CarMode.BEEPS] beeps [CarMode.BEEP_GAP_MS] apart, then
 *  chord 1 exactly one gap after the last beep, then [CarMode.ROUNDS] passes of [slots]
 *  bars. Both the beeps and the chords are sequencer steps on one clock, so the lead-in
 *  alignment is sample-exact. */
object CarSchedule {
    fun stepAt(index: Long, slots: Int): CarStep {
        if (index < CarMode.BEEPS) return CarStep.Beep(index.toInt())
        if (slots <= 0) return CarStep.End
        val k = index - CarMode.BEEPS
        val round = (k / slots).toInt() + 1
        if (round > CarMode.ROUNDS) return CarStep.End
        return CarStep.Bar(round, (k % slots).toInt())
    }
}
