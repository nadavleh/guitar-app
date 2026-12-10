package app.guitar.audio

import org.junit.jupiter.api.Tag
import kotlin.math.abs
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

@Tag("audio")
class FreeverbTest {
    @Test
    fun `impulse produces a tail that develops then rings out`() {
        val rv = Freeverb(sampleRate = 48000, wet = 0.5f)
        // Inject an impulse in one production-sized (128-frame) block.
        val l = FloatArray(128); val r = FloatArray(128)
        l[0] = 1f; r[0] = 1f
        rv.process(l, r, 128)
        // Wet only (B3): no dry copy, and the comb delays (> 1000 frames) have not cycled
        // yet, so the impulse block itself comes back silent.
        for (i in 0 until 128) assertTrue(l[i] == 0f && r[i] == 0f, "no dry passthrough at $i: ${l[i]}")

        // Feed silence in 128-frame blocks (as the mixer does). The comb delay lines take
        // ~1100+ samples to cycle, so the wet tail first develops (isRingingOut == false),
        // then decays back below threshold (isRingingOut == true).
        var sawTail = false
        var rangOut = false
        var iterations = 0
        while (iterations < 8000) {
            val s = FloatArray(128); val s2 = FloatArray(128)
            rv.process(s, s2, 128)
            if (!rv.isRingingOut()) sawTail = true
            if (sawTail && rv.isRingingOut()) { rangOut = true; break }
            iterations++
        }
        assertTrue(sawTail, "reverb tail should develop after the impulse")
        assertTrue(rangOut, "reverb should then decay to silence (ran $iterations blocks)")
    }

    @Test
    fun `stays bounded (no runaway feedback)`() {
        val rv = Freeverb(sampleRate = 48000, wet = 0.5f)
        val l = FloatArray(48000) { 0.5f }; val r = FloatArray(48000) { 0.5f }
        rv.process(l, r, 48000)
        for (i in l.indices) assertTrue(abs(l[i]) < 4f && !l[i].isNaN(), "L[$i]=${l[i]}")
    }

    @Test
    fun `worst-case room and full-scale input stays finite and bounded`() {
        val rv = Freeverb(sampleRate = 48000, roomSize = 1.0f, damp = 0.5f, wet = 0.5f)
        val l = FloatArray(48000) { 1f }; val r = FloatArray(48000) { 1f }  // sustained full-scale
        rv.process(l, r, 48000)
        for (i in l.indices) {
            assertTrue(l[i].isFinite() && r[i].isFinite(), "non-finite at $i: L=${l[i]} R=${r[i]}")
            assertTrue(kotlin.math.abs(l[i]) < 12f, "L[$i]=${l[i]} exceeds expected bound")
        }
    }

    @Test
    fun `process returns the wet signal only, never the dry input`() {
        // The send bus is added to the output by the mixer; if it still held the dry copy,
        // the Reverb control would raise the dry level too (output = dry*(1+send) + wet).
        val rv = Freeverb(sampleRate = 48000)
        val l = FloatArray(1000) { 0.5f }; val r = FloatArray(1000) { -0.25f }
        rv.process(l, r, 1000)
        for (i in 0 until 1000) assertTrue(l[i] == 0f && r[i] == 0f, "dry leaked at $i: L=${l[i]} R=${r[i]}")
        val l2 = FloatArray(4000) { 0.5f }; val r2 = FloatArray(4000) { 0.5f }
        rv.process(l2, r2, 4000)
        assertTrue(l2.any { abs(it) > 1e-4f }, "a wet tail arrives once the combs cycle")
        assertTrue(l2.all { abs(it) < 0.5f }, "and it is the (much quieter) wet signal, not 0.5 dry")
    }
}
