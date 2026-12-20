package app.guitar.theory

import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Review C5: chord loops on the shared StepSequencer with a virtual clock.
 *  Mirrored by chorect-web test/verify/sequencer.ts. */
@Tag("ear")
class ChordLoopTest {
    private val sr = 48_000

    private class VirtualClock : SequencerClock<String> {
        var now = 0L
        val scheduled = ArrayList<Pair<Long, String>>()
        override fun nowFrames() = now
        override fun scheduleAt(frame: Long, event: String) { scheduled.add(frame to event) }
        override suspend fun sleepUntil(frame: Long) { if (frame > now) now = frame }
    }

    /** Pump with jittery wake-ups (each one 0-37 ms late) until the sequence ends or [until]. */
    private fun <C> drive(seq: StepSequencer<String, C>, clock: VirtualClock, until: Long, onCue: (Long, C) -> Unit = { _, _ -> }) {
        var k = 0
        while (clock.now < until) {
            val wake = seq.pump(clock) { onCue(clock.now, it) }
            if (wake == Long.MAX_VALUE) break
            val jitter = ((k++ * 7919) % 38) * sr / 1000L
            clock.now = maxOf(clock.now + 1, minOf(wake + jitter, until))
        }
    }

    @Test fun `exact bar length has no ms truncation`() {
        assertEquals(4 * 60.0 * sr / 140, ChordTiming.barFrames(140, sr), 1e-9)
        // The old 60_000L / bpm beat was 428 ms at 140 BPM: 0.13 % fast.
        assertTrue(ChordTiming.barFrames(140, sr) / sr * 1000 > 4 * 428.0)
        assertEquals(1542, ChordTiming.sustainMillis(ChordTiming.barFrames(140, sr), sr))
        assertEquals(200, ChordTiming.sustainMillis(100.0, sr))
    }

    @Test fun `100 bars at 140 BPM land on exact frames despite late wake-ups`() {
        val clock = VirtualClock()
        val bar = ChordTiming.barFrames(140, sr)
        val src = ScriptSource<String, Int> { i -> ScriptStep(bar, listOf("chord$i"), i.toInt()) }
        val seq = StepSequencer(src, sr)
        seq.start(960)
        drive(seq, clock, (960 + 100 * bar).toLong() + 1)
        assertTrue(clock.scheduled.size >= 100)
        for (i in 0 until 100) {
            val (f, e) = clock.scheduled[i]
            assertEquals("chord$i", e)
            assertEquals(Math.round(960 + i * bar), f, "bar $i drifted")
        }
    }

    @Test fun `a looped progression wraps and a tempo edit applies from the next bar`() {
        val clock = VirtualClock()
        var bpm = 120
        val chords = listOf("C", "Am", "F", "G")
        val src = ScriptSource<String, Int> { i ->
            val k = (i % chords.size).toInt()
            ScriptStep(ChordTiming.barFrames(bpm, sr), listOf(chords[k]), k)
        }
        val seq = StepSequencer(src, sr)
        seq.start(0)
        drive(seq, clock, 4L * 2 * sr + 10)           // 4 bars of 2 s
        bpm = 60
        drive(seq, clock, 20L * sr)
        val ev = clock.scheduled.map { it.second }
        assertEquals(listOf("C", "Am", "F", "G", "C", "Am"), ev.take(6))
        val f = clock.scheduled.map { it.first }
        assertEquals(0L, f[0])
        assertEquals(2L * sr, f[1])
        // Bar 4 was queued (within the horizon) before the edit; bar 5 onward is 4 s long.
        val d = f.zipWithNext { a, b -> b - a }
        assertTrue(d.first() == 2L * sr && d.last() == 4L * sr)
    }

    @Test fun `car mode - chord 1 lands exactly one gap after beep 3 and the end cue after the last bar`() {
        val clock = VirtualClock()
        val slots = 4
        val bar = ChordTiming.barFrames(140, sr)
        val gap = ChordTiming.msFrames(CarMode.BEEP_GAP_MS, sr)
        val src = ScriptSource<String, CarStep>(endCue = CarStep.End) { index ->
            when (val st = CarSchedule.stepAt(index, slots)) {
                is CarStep.Beep -> ScriptStep(gap, listOf("beep${st.k}"), null)
                is CarStep.Bar -> ScriptStep(bar, listOf("r${st.round}s${st.slot}"), st)
                CarStep.End -> null
            }
        }
        val seq = StepSequencer(src, sr)
        seq.start(1000)
        val cues = ArrayList<Pair<Long, CarStep>>()
        drive(seq, clock, 200L * sr) { at, c -> cues.add(at to c) }
        val s = clock.scheduled
        assertEquals(listOf("beep0", "beep1", "beep2", "r1s0"), s.take(4).map { it.second })
        val beep3 = s[2].first
        val chord1 = s[3].first
        assertEquals(Math.round(gap), chord1 - beep3, "chord 1 must land one gap after beep 3")
        assertEquals(Math.round(1000 + CarMode.LEAD_IN_MS * sr / 1000.0), chord1)
        // Every bar of every round, exactly.
        assertEquals(CarMode.BEEPS + CarMode.ROUNDS * slots, s.size)
        for (k in 0 until CarMode.ROUNDS * slots) {
            assertEquals(Math.round(1000 + 3 * gap + k * bar), s[CarMode.BEEPS + k].first, "bar $k")
        }
        // Round/slot cues in order, then End — delivered once the last bar is OVER.
        val bars = cues.mapNotNull { it.second as? CarStep.Bar }
        assertEquals(CarMode.ROUNDS * slots, bars.size)
        assertEquals(CarStep.Bar(1, 0), bars.first())
        assertEquals(CarStep.Bar(CarMode.ROUNDS, slots - 1), bars.last())
        val end = cues.last()
        assertEquals(CarStep.End, end.second)
        assertTrue(end.first >= Math.round(1000 + 3 * gap + CarMode.ROUNDS * slots * bar))
        assertTrue(seq.finished)
    }

    @Test fun `car schedule step map`() {
        assertEquals(CarStep.Beep(0), CarSchedule.stepAt(0, 4))
        assertEquals(CarStep.Bar(1, 0), CarSchedule.stepAt(3, 4))
        assertEquals(CarStep.Bar(2, 1), CarSchedule.stepAt(8, 4))
        assertEquals(CarStep.End, CarSchedule.stepAt(3L + CarMode.ROUNDS * 4, 4))
        assertEquals(CarStep.End, CarSchedule.stepAt(3, 0))
    }
}
