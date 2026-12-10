package app.guitar.theory

import org.junit.jupiter.api.Tag
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Virtual-clock tests for the shared sequencer core (review C6, C1, C2, C4).
 *  Mirrored by chorect-web test/verify/sequencer.ts. */
@Tag("rhythm")
class StepSequencerTest {
    private val sr = 48_000

    /** Audio clock whose time only moves when the sequencer sleeps (or a test stalls it). */
    private class VirtualClock : SequencerClock<Int> {
        var now = 0L
        /** (frame, event, now-at-scheduling) */
        val scheduled = ArrayList<Triple<Long, Int, Long>>()
        override fun nowFrames() = now
        override fun scheduleAt(frame: Long, event: Int) { scheduled.add(Triple(frame, event, now)) }
        override suspend fun sleepUntil(frame: Long) { if (frame > now) now = frame }
    }

    /** One event per step = the step index; length from [lenFrames] (read live). */
    private class Steps(var lenFrames: (Long) -> Double, val early: Double = 0.0, val cueLead: Double = 0.0) :
        StepSource<Int, Long> {
        override fun step(index: Long, onsetFrame: Double, sink: StepSink<Int, Long>): Double {
            sink.event(onsetFrame, index.toInt())
            sink.cue(onsetFrame - cueLead, index)
            return lenFrames(index)
        }
        override fun maxEarlyFrames() = early
    }

    /** Pump/sleep with the virtual clock until [until] frames. */
    private fun <C> drive(seq: StepSequencer<Int, C>, clock: VirtualClock, until: Long, onCue: (C) -> Unit = {}) {
        while (clock.now < until) {
            val wake = seq.pump(clock, onCue)
            if (wake == Long.MAX_VALUE) break
            clock.now = maxOf(clock.now + 1, minOf(wake, until))
        }
    }

    @Test fun `constant tempo lands every onset on the exact frame`() {
        val clock = VirtualClock()
        val seq = StepSequencer(Steps({ 60.0 / 120 * sr }), sr)
        seq.start(0)
        drive(seq, clock, 10L * sr)
        val frames = clock.scheduled.map { it.first }
        assertTrue(frames.size >= 20)
        frames.forEachIndexed { i, f -> assertEquals(i * 24_000L, f) }
    }

    @Test fun `fractional step length never drifts`() {
        val clock = VirtualClock()
        val len = 60.0 / 140 * sr                  // 20571.43 frames
        val seq = StepSequencer(Steps({ len }), sr)
        seq.start(100)
        drive(seq, clock, 300L * sr)
        clock.scheduled.forEachIndexed { i, (f, ev, _) ->
            assertEquals(i, ev)
            assertEquals(Math.round(100 + i * len), f, "beat $i drifted")
        }
    }

    @Test fun `events are queued within the horizon and never in the past`() {
        val clock = VirtualClock()
        val seq = StepSequencer(Steps({ 60.0 / 300 / 4 * sr }), sr)   // fast 16ths
        seq.start(0)
        drive(seq, clock, 5L * sr)
        for ((f, _, at) in clock.scheduled) {
            assertTrue(f >= at, "event at $f scheduled late (now $at)")
            assertTrue(f - at <= seq.horizonFrames + 1, "event at $f queued too early (now $at)")
        }
    }

    @Test fun `a tempo change takes effect at the next queued step`() {
        val clock = VirtualClock()
        var bpm = 100.0
        val seq = StepSequencer(Steps({ 60.0 / bpm * sr }), sr)
        seq.start(0)
        drive(seq, clock, 3L * sr)
        val before = clock.scheduled.size
        bpm = 150.0
        drive(seq, clock, 8L * sr)
        val f = clock.scheduled.map { it.first }
        // Steps queued before the change keep the old length; afterwards the new one.
        for (i in 1 until before) assertEquals(28_800L, f[i] - f[i - 1])
        for (i in before + 1 until f.size) assertEquals(19_200L, f[i] - f[i - 1])
        // The change is heard within one horizon + one old step of when it was made.
        assertTrue(f[before] - 3L * sr <= seq.horizonFrames + 28_800)
    }

    @Test fun `swing onsets match the exact swung grid`() {
        val clock = VirtualClock()
        val meter = PercussionMeter()
        val swing = 60
        val seq = StepSequencer(Steps({ i ->
            PercussionTiming.swungSlotMsExact((i % meter.totalSlots).toInt(), 90, swing, meter) / 1000.0 * sr
        }), sr)
        seq.start(0)
        drive(seq, clock, 8L * sr)
        clock.scheduled.forEachIndexed { i, (f, _, _) ->
            val cycle = i / meter.totalSlots
            val slot = i % meter.totalSlots
            val ms = cycle * PercussionTiming.slotMsExact(90) * meter.totalSlots +
                PercussionTiming.swungOnsetMsExact(slot, 90, swing, meter) -
                PercussionTiming.swungOnsetMsExact(0, 90, swing, meter)
            assertTrue(kotlin.math.abs(ms / 1000.0 * sr - f) <= 1.0, "slot $i at $f, want ${ms / 1000.0 * sr}")
        }
    }

    @Test fun `a stall skips the missed steps instead of bursting them (C1)`() {
        val clock = VirtualClock()
        val beat = 12_000.0                         // 240 bpm
        val seq = StepSequencer(Steps({ beat }), sr)
        seq.start(0)
        drive(seq, clock, 2L * sr)
        val before = clock.scheduled.size
        clock.now += 3L * sr                        // the process froze for 3 s
        seq.pump(clock) {}
        val burst = clock.scheduled.drop(before)
        // Only what fits the horizon (+ the one late-but-in-grace step) is queued — not 12 beats.
        assertTrue(burst.size <= (seq.horizonFrames / beat).toInt() + 2, "burst of ${burst.size}")
        assertTrue(burst.all { it.first >= clock.now - seq.graceFrames }, "a missed step was played")
        assertTrue(seq.skippedSteps >= 10)
        // The grid is kept: every onset is still a whole number of beats from the start.
        for ((f, _, _) in clock.scheduled) assertEquals(0L, f % 12_000L)
        // And the step index kept walking (events carry the index) — no gap in the grid count.
        val idx = burst.first().second
        assertEquals(Math.round(burst.first().first / beat).toInt(), idx)
    }

    @Test fun `a very long stall resyncs to now`() {
        val clock = VirtualClock()
        val seq = StepSequencer(Steps({ 1_000.0 }), sr)
        seq.start(0)
        drive(seq, clock, sr.toLong())
        clock.now += (StepSequencer.MAX_SKIP_STEPS + 50) * 1_000L
        val before = clock.scheduled.size
        seq.pump(clock) {}
        val next = clock.scheduled.drop(before)
        assertTrue(next.isNotEmpty())
        assertTrue(next.all { it.first >= clock.now })
        assertTrue(next.size <= (seq.horizonFrames / 1_000).toInt() + 1)
    }

    @Test fun `early events are queued ahead of their step so they are never late`() {
        val clock = VirtualClock()
        val len = 60.0 / 10 / 4 * sr                // 10 bpm 16ths: 72000 frames
        val early = 0.4 * len                        // swing anticipation up to 0.4 slot
        val src = object : StepSource<Int, Long> {
            override fun step(index: Long, onsetFrame: Double, sink: StepSink<Int, Long>): Double {
                sink.event(onsetFrame - early, index.toInt())
                return len
            }
            override fun maxEarlyFrames() = early
        }
        val seq = StepSequencer(src, sr)
        seq.start(early.toLong() + 1)
        drive(seq, clock, 40L * sr)
        for ((f, _, at) in clock.scheduled) assertTrue(f >= at, "anticipated hit at $f queued late ($at)")
    }

    @Test fun `cues arrive in frame order, each once its frame is reached`() {
        val clock = VirtualClock()
        val seq = StepSequencer(Steps({ 6_000.0 }, cueLead = 1_000.0), sr)
        seq.start(2_000)
        val got = ArrayList<Pair<Long, Long>>()
        drive(seq, clock, sr.toLong()) { c -> got.add(c to clock.now) }
        assertTrue(got.size >= 7)
        got.forEachIndexed { i, (cue, at) ->
            assertEquals(i.toLong(), cue)
            val due = 2_000 + i * 6_000L - 1_000
            assertEquals(due, at, "cue $i delivered at $at, due $due")
        }
    }

    @Test fun `a source can end the sequence and run returns`() {
        val clock = VirtualClock()
        val seq = StepSequencer(Steps({ i -> if (i < 3) 4_800.0 else 0.0 }), sr)
        seq.start(0)
        var done = false
        suspend { seq.run(clock, { true }) {} }.startCoroutine(Continuation(EmptyCoroutineContext) { done = true })
        assertTrue(done)
        assertTrue(seq.finished)
        assertEquals(listOf(0L, 4_800L, 9_600L, 14_400L), clock.scheduled.map { it.first })
    }

    @Test fun `run keeps the exact grid while sleeping in bounded naps`() {
        val clock = VirtualClock()
        val seq = StepSequencer(Steps({ 60.0 / 75 * sr }), sr)
        seq.start(0)
        suspend { seq.run(clock, { clock.now < 20L * sr }) {} }
            .startCoroutine(Continuation(EmptyCoroutineContext) {})
        clock.scheduled.forEachIndexed { i, (f, _, _) -> assertEquals(i * 38_400L, f) }
    }
}
