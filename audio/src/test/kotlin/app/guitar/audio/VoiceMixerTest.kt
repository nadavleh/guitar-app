package app.guitar.audio

import org.junit.jupiter.api.Tag
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

@Tag("audio")
class VoiceMixerTest {
    // Center pan (default 0.0) applies constant-power gL = gR = cos(pi/4) to every
    // voice (Task 7). Values below are the M1 raw sums scaled by this factor.
    private val centerGain = 0.70710678f

    /** Mixer without the limiter's look-ahead delay, so sample indices line up with the
     *  voices'. The default (delayed) mixer is pinned against this one below. */
    private fun mixer() = VoiceMixer(sampleRate = 48000, limiterLookaheadMs = 0.0)

    private fun longVoice(level: Float, delay: Int = 0, group: String? = null, key: String? = null) =
        MixVoice(BufferSource(FloatArray(48000) { level }), delayFrames = delay,
            envelope = AmpEnvelope(48000, 0.0, 20.0), group = group, chokeKey = key)

    @Test
    fun `sums two voices sample-accurately (mono, L equals R in M1)`() {
        val m = mixer()
        m.add(MixVoice(BufferSource(floatArrayOf(0.2f, 0.2f, 0.2f))))
        m.add(MixVoice(BufferSource(floatArrayOf(0.1f, 0.1f))))
        val l = FloatArray(3); val r = FloatArray(3)
        m.mixBlock(l, r, 3)
        assertEquals(0.3f * centerGain, l[0], 1e-5f)
        assertEquals(0.3f * centerGain, l[1], 1e-5f)
        assertEquals(0.2f * centerGain, l[2], 1e-5f)   // 2nd voice drained
        assertEquals(l.toList(), r.toList())
    }

    @Test
    fun `delayFrames postpones a voice on the mixer clock`() {
        val m = mixer()
        m.add(MixVoice(BufferSource(floatArrayOf(1f, 1f)), delayFrames = 2))
        val l = FloatArray(4); val r = FloatArray(4)
        m.mixBlock(l, r, 4)
        val expected = listOf(0f, 0f, centerGain, centerGain)
        for (idx in expected.indices) assertEquals(expected[idx], l[idx], 1e-5f)
    }

    @Test
    fun `hard-left pan routes signal to L only`() {
        val m = mixer()
        m.add(MixVoice(BufferSource(floatArrayOf(0.8f)), pan = -1.0))
        val l = FloatArray(1); val r = FloatArray(1)
        m.mixBlock(l, r, 1)
        assertTrue(l[0] > 0.79f && r[0] < 0.01f, "L=${l[0]} R=${r[0]}")
    }

    @Test
    fun `changing pan after creation updates the cached gains`() {
        val v = MixVoice(BufferSource(floatArrayOf(0.8f, 0.8f)))
        assertEquals(centerGain, v.panGainL, 1e-6f)
        v.pan = 1.0
        val (l, r) = Panner.gains(1.0)
        assertEquals(l, v.panGainL, 0f)
        assertEquals(r, v.panGainR, 0f)
        val m = mixer()
        m.add(v)
        val bl = FloatArray(1); val br = FloatArray(1)
        m.mixBlock(bl, br, 1)
        assertTrue(bl[0] < 0.01f && br[0] > 0.79f, "L=${bl[0]} R=${br[0]}")
    }

    @Test
    fun `finished voices are removed`() {
        val m = mixer()
        m.add(MixVoice(BufferSource(floatArrayOf(0.5f))))
        val l = FloatArray(2); val r = FloatArray(2)
        m.mixBlock(l, r, 2)
        assertEquals(0, m.activeCount)
    }

    @Test
    fun `releaseAll fades voices instead of cutting`() {
        val m = mixer()
        m.add(MixVoice(BufferSource(FloatArray(48000) { 1f }), envelope = AmpEnvelope(48000, 0.0, 1.0)))
        val l = FloatArray(48); val r = FloatArray(48)
        m.mixBlock(l, r, 48)                 // sustain ~1
        m.releaseAll()
        val l2 = FloatArray(96); val r2 = FloatArray(96)
        m.mixBlock(l2, r2, 96)
        assertTrue(l2[0] > 0f, "release should fade, not instantly zero")
        assertEquals(0f, l2[95], 1e-4f)
        assertEquals(0, m.activeCount, "silent voice removed")
    }

    @Test
    fun `releaseGroup fades only the tagged bus and leaves the rest ringing`() {
        // The chord bus: a new chord damps the previous one, but the drums under it
        // (untagged) must keep playing. A sampled voicing ignores its sustain argument,
        // so this is the ONLY thing stopping the last chord ringing over the next.
        val m = mixer()
        val chord = MixVoice(BufferSource(FloatArray(48000) { 1f }),
            envelope = AmpEnvelope(48000, 0.0, 1.0), group = AudioEngine.PITCHED_GROUP)
        val drum = MixVoice(BufferSource(FloatArray(48000) { 1f }),
            envelope = AmpEnvelope(48000, 0.0, 1.0))
        m.add(chord); m.add(drum)
        val l = FloatArray(48); val r = FloatArray(48)
        m.mixBlock(l, r, 48)
        m.releaseGroup(AudioEngine.PITCHED_GROUP)
        val l2 = FloatArray(96); val r2 = FloatArray(96)
        m.mixBlock(l2, r2, 96)
        assertEquals(1, m.activeCount, "only the tagged voice should have been released")
        // What is left is the drum, still at full pre-master amplitude (the master
        // limiter pulls the summed OUTPUT down, so assert on the voice's own peak).
        val l3 = FloatArray(48); val r3 = FloatArray(48)
        m.mixBlock(l3, r3, 48)
        assertEquals(1f, drum.lastPeak, 1e-4f, "the untagged voice must be untouched")
        assertTrue(l3.any { it > 0.4f }, "the drum should still be audible")
    }

    @Test
    fun `releaseGroup ignores an unknown group and never touches chokeKey voices`() {
        val m = mixer()
        val v = MixVoice(BufferSource(FloatArray(4800) { 1f }),
            envelope = AmpEnvelope(48000, 0.0, 1.0), chokeKey = "pandeiro")
        m.add(v)
        val l = FloatArray(48); val r = FloatArray(48)
        m.mixBlock(l, r, 48)
        m.releaseGroup(AudioEngine.PITCHED_GROUP)   // percussion carries a chokeKey, not a group
        val l2 = FloatArray(48); val r2 = FloatArray(48)
        m.mixBlock(l2, r2, 48)
        assertEquals(0.70710678f, l2[47], 1e-4f, "an untagged voice must keep sounding")
        assertEquals(1, m.activeCount)
    }

    @Test
    fun `lastPeak is per-block and a fresh voice is not the steal target`() {
        val m = mixer()
        val loud = MixVoice(BufferSource(FloatArray(1000) { 0.9f }))
        val quiet = MixVoice(BufferSource(FloatArray(1000) { 0.02f }))
        m.add(loud); m.add(quiet)
        val l = FloatArray(128); val r = FloatArray(128)
        m.mixBlock(l, r, 128)
        // per-block peak reflects actual current loudness, not a historical max
        assertTrue(quiet.lastPeak < loud.lastPeak, "quiet=${quiet.lastPeak} loud=${loud.lastPeak}")
        assertTrue(quiet.lastPeak > 0f, "quiet voice did sound this block")
        // a freshly-added, not-yet-mixed voice stays at the high sentinel so it won't be stolen
        val fresh = MixVoice(BufferSource(FloatArray(1000) { 0.9f }))
        m.add(fresh)
        assertEquals(Float.MAX_VALUE, fresh.lastPeak)
        // therefore the quietest actually-sounding voice is the steal target, not the fresh one
        assertTrue(quiet.lastPeak < fresh.lastPeak)
    }

    @Test
    fun `reverb send produces a decaying tail after the source ends and isRingingOut flips`() {
        val m = mixer()
        m.add(MixVoice(BufferSource(FloatArray(64) { 0.8f }), reverbSend = 0.5f))
        val l = FloatArray(64); val r = FloatArray(64)
        m.mixBlock(l, r, 64)                 // source plays; feeds reverb
        assertEquals(0, m.activeCount)       // dry source drained + removed

        // The comb delay lines (~1100+ samples, per FreeverbTest) haven't cycled yet at
        // this point, so isRingingOut() may still read true for a few more blocks before
        // the wet tail actually arrives at the output. Pump silence and track the same
        // develop-then-decay shape FreeverbTest verifies directly: the tail becomes
        // audible and isRingingOut() reads false while it rings, then flips back to
        // true once it has fully decayed.
        var heardTail = false
        var sawRinging = false
        var rangOut = false
        var iterations = 0
        while (iterations < 8000) {
            val bl = FloatArray(64); val br = FloatArray(64)
            m.mixBlock(bl, br, 64)
            if (bl.any { kotlin.math.abs(it) > 1e-4f }) heardTail = true
            if (!m.isRingingOut()) sawRinging = true
            if (sawRinging && m.isRingingOut()) { rangOut = true; break }
            iterations++
        }
        assertTrue(heardTail, "expected an audible reverb tail after the source ended")
        assertTrue(sawRinging, "expected isRingingOut() to read false while the tail was ringing")
        assertTrue(rangOut, "expected isRingingOut() to flip back to true once the tail decayed (ran $iterations blocks)")
    }

    @Test
    fun `the default look-ahead mixer equals the zero-latency one delayed by latencyFrames`() {
        val ref = mixer()
        val dut = VoiceMixer(sampleRate = 48000)
        assertEquals(48, dut.latencyFrames, "1 ms at 48 kHz")
        for (m in listOf(ref, dut)) m.add(MixVoice(BufferSource(FloatArray(300) { (it % 7) * 0.05f }), reverbSend = 0.3f))
        val rl = FloatArray(512); val rr = FloatArray(512); ref.mixBlock(rl, rr, 512)
        val dl = FloatArray(512); val dr = FloatArray(512); dut.mixBlock(dl, dr, 512)
        for (i in 0 until 48) assertEquals(0f, dl[i], "look-ahead delay emits silence first ($i)")
        for (i in 0 until 512 - 48) assertEquals(rl[i], dl[i + 48], 1e-6f, "sample $i")
    }

    @Test
    fun `voice cap ignores delayed voices - 6 sounding notes plus 12 queued drum hits`() {
        // B2: pre-queued drum hits for the next slot used to count toward the cap and push
        // a sounding chord tone out. Even with a cap of 6 nothing audible may be released.
        for (cap in listOf(6, VoiceMixer.DEFAULT_MAX_VOICES)) {
            val m = mixer()
            val notes = List(6) { longVoice(0.05f + it * 0.01f, group = AudioEngine.PITCHED_GROUP) }
            notes.forEach { m.addAndCap(it, cap) }
            m.mixBlock(FloatArray(128), FloatArray(128), 128)          // real lastPeaks now
            val drums = List(12) { longVoice(0.3f, delay = 2000 + it * 500) }
            drums.forEach { m.addAndCap(it, cap) }
            m.mixBlock(FloatArray(128), FloatArray(128), 128)
            assertTrue(notes.none { it.envelope.isReleasing }, "cap=$cap released a sounding note")
            assertTrue(drums.none { it.envelope.isReleasing }, "cap=$cap released a queued drum hit")
            assertEquals(18, m.activeCount)
        }
    }

    @Test
    fun `voice cap ignores releasing voices and steals the quietest audible one`() {
        val m = mixer()
        val fading = List(4) { longVoice(0.2f) }
        fading.forEach { m.add(it) }
        m.mixBlock(FloatArray(64), FloatArray(64), 64)
        m.releaseAll()                                         // 4 voices now fading out
        val notes = List(6) { longVoice(0.02f + it * 0.01f) }
        notes.forEach { m.addAndCap(it, 6) }
        m.mixBlock(FloatArray(64), FloatArray(64), 64)
        assertTrue(notes.none { it.envelope.isReleasing }, "fading voices must not count toward the cap")
        // One more audible voice over the cap: the quietest SOUNDING voice goes, not the new one.
        val extra = longVoice(0.5f)
        m.addAndCap(extra, 6)
        m.mixBlock(FloatArray(64), FloatArray(64), 64)
        assertTrue(notes[0].envelope.isReleasing, "quietest audible voice is the steal target")
        assertTrue(notes.drop(1).none { it.envelope.isReleasing } && !extra.envelope.isReleasing)
    }

    @Test
    fun `reverb send leaves the dry level unchanged`() {
        // B3: the send bus used to carry a dry copy that the mixer added back, so turning
        // the Reverb up also made the dry note louder. The comb delays are > 1000 frames,
        // so the first 512 frames are pure dry signal and must not depend on the send.
        val dry = mixer(); val wet = mixer()
        dry.add(MixVoice(BufferSource(FloatArray(512) { 0.4f }), reverbSend = 0f))
        wet.add(MixVoice(BufferSource(FloatArray(512) { 0.4f }), reverbSend = 0.8f))
        val al = FloatArray(512); val ar = FloatArray(512); dry.mixBlock(al, ar, 512)
        val bl = FloatArray(512); val br = FloatArray(512); wet.mixBlock(bl, br, 512)
        for (i in 0 until 512) assertEquals(al[i], bl[i], 1e-7f, "dry level changed by the send at $i")
        assertEquals(0.4f * centerGain, bl[100], 1e-6f)
    }

    @Test
    fun `clearReverb ducks the return over 10 ms, flushes the tail, and never hard-cuts`() {
        // B4: a twin mixer without the cut is the reference; the cut one must follow it
        // scaled by a linear 480-sample ramp to zero, then stay silent (tail flushed).
        val ref = mixer(); val cut = mixer()
        for (m in listOf(ref, cut)) m.add(MixVoice(BufferSource(FloatArray(4800) { 0.3f }), reverbSend = 1f))
        repeat(60) {   // 60 x 128 = 7680 frames: the source ended, the tail rings
            ref.mixBlock(FloatArray(128), FloatArray(128), 128)
            cut.mixBlock(FloatArray(128), FloatArray(128), 128)
        }
        cut.clearReverb()
        val rl = FloatArray(1024); val rr = FloatArray(1024); ref.mixBlock(rl, rr, 1024)
        val cl = FloatArray(1024); val cr = FloatArray(1024); cut.mixBlock(cl, cr, 1024)
        assertTrue(rl.take(480).any { kotlin.math.abs(it) > 1e-3f }, "the reference tail should be audible")
        for (i in 0 until 480) {
            val g = 1f - (i + 1) / 480f
            assertEquals(rl[i] * g, cl[i], 1e-4f + kotlin.math.abs(rl[i]) * 1e-3f, "ramp sample $i")
        }
        for (i in 480 until 1024) assertEquals(0f, cl[i], "ducked to silence at $i")
        val nl = FloatArray(1024); val nr = FloatArray(1024); cut.mixBlock(nl, nr, 1024)
        assertTrue(nl.all { kotlin.math.abs(it) < 1e-6f }, "the tail was flushed, nothing comes back")
        assertTrue(cut.isIdle(), "idle once the return is back up and nothing rings")
    }

    @Test
    fun `chokeKey still chokes the newest same-key voice after swap-removal reorders the list`() {
        val m = mixer()
        val x = MixVoice(BufferSource(FloatArray(10) { 0.1f }))            // finishes in block 1
        val a = longVoice(0.1f, key = "k")
        val c = longVoice(0.1f, delay = 100_000, key = "k")              // a.releaseIn = 100000
        m.add(x); m.add(a); m.add(c)
        m.mixBlock(FloatArray(64), FloatArray(64), 64)                    // x removed: c swapped ahead of a
        val aRelease = a.releaseIn
        val d = longVoice(0.1f, delay = 5, key = "k")
        m.add(d)
        m.mixBlock(FloatArray(1), FloatArray(1), 1)
        assertEquals(4, c.releaseIn, "the NEWEST key-k voice is choked at d's onset (5 - 1 frame)")
        assertEquals(aRelease - 1, a.releaseIn, "the older voice keeps its own schedule")
    }

    @Test
    fun `callers on other threads never corrupt the mixer (lock-free command queue)`() {
        // B5: voices are owned by the mixing thread; producers only enqueue. Hammer it.
        val m = mixer()
        val finished = java.util.concurrent.atomic.AtomicInteger()
        class Counting(n: Int) : VoiceSource {
            private val inner = BufferSource(FloatArray(n) { 0.01f })
            private var done = false
            override fun render(out: FloatArray, count: Int): Int {
                val k = inner.render(out, count)
                if (inner.isFinished && !done) { done = true; finished.incrementAndGet() }
                return k
            }
            override val isFinished: Boolean get() = inner.isFinished
        }
        val total = 4000
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val producers = List(3) { p ->
            Thread {
                try {
                    for (k in 0 until total / 4) {
                        m.addAndCap(MixVoice(Counting(200 + k % 50), delayFrames = k % 300,
                            group = if (k % 2 == 0) AudioEngine.PITCHED_GROUP else null,
                            chokeKey = if (k % 5 == 0) "k$p" else null), VoiceMixer.DEFAULT_MAX_VOICES)
                        when (k % 97) {
                            0 -> m.releaseGroup("other")
                            1 -> m.setEq((k % 13).toFloat(), 0f, -3f)
                            2 -> m.clearReverb()
                        }
                    }
                } catch (t: Throwable) { errors.add(t) }
            }
        }
        val l = FloatArray(128); val r = FloatArray(128)
        producers.forEach { it.start() }
        val deadline = System.nanoTime() + 20_000_000_000L
        val expected = 3 * (total / 4)
        while (System.nanoTime() < deadline) {
            m.mixBlock(l, r, 128)
            for (i in 0 until 128) assertTrue(l[i].isFinite() && r[i].isFinite())
            if (producers.none { it.isAlive } && m.isIdle()) break
        }
        producers.forEach { it.join() }
        assertTrue(errors.isEmpty(), "producer threw: ${errors.firstOrNull()}")
        assertEquals(0, m.activeCount, "every voice was mixed and retired")
        // Voices stolen by the cap fade out before their buffers end, so not all count as
        // "finished" — but every one that played to the end was seen exactly once.
        assertTrue(finished.get() in 1..expected, "finished=${finished.get()}")
    }
}
