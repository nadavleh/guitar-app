package app.guitar.audio

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Tag("audio")
class KarplusStrongSourceTest {
    private fun hashOf(a: FloatArray): Int = java.util.Arrays.hashCode(a)

    /** Drain [src] in blocks cycling through [blocks] sizes. */
    private fun stream(src: VoiceSource, total: Int, blocks: IntArray): FloatArray {
        val out = FloatArray(total)
        val tmp = FloatArray(blocks.max())
        var pos = 0
        var k = 0
        while (!src.isFinished) {
            val want = blocks[k++ % blocks.size]
            val n = src.render(tmp, want)
            System.arraycopy(tmp, 0, out, pos, n)
            pos += n
            if (n < want) break
        }
        assertEquals(total, pos, "streamed length")
        assertTrue(src.isFinished)
        assertEquals(0, src.render(tmp, 16), "a drained source produces nothing more")
        return out
    }

    /** Golden hashes captured from the whole-buffer PluckedSynth BEFORE it became a wrapper
     *  around the streaming source: the refactor must not change a single output bit. */
    @Test
    fun `synthesize output is bit-identical to the pre-streaming whole-buffer render`() {
        val s = PluckedSynth(48000)
        val got = listOf(
            hashOf(s.synthesize(40, 1.0, seed = 7L)),
            hashOf(s.synthesize(69, 0.5, seed = 42L, damping = 0.989, amplitude = 0.55, brightnessDecay = 0.6)),
            hashOf(s.synthesize(84, 0.25, seed = 3L, damping = 0.994, amplitude = 0.42, brightnessDecay = 0.25, brightnessTauSec = 0.2)),
            hashOf(s.synthesizeFrequency(432.0, 0.3, seed = 11L, brightnessDecay = 0.6)),
            hashOf(PluckedSynth(44100).synthesize(52, 0.01, seed = 5L, brightnessDecay = 0.6)),
        )
        assertEquals(listOf(-1309463298, 1961402252, 1804499711, 1880803135, 568130220), got)
    }

    @Test
    fun `block-by-block streaming equals the whole-buffer render bit for bit`() {
        val s = PluckedSynth(48000)
        for ((midi, dur) in listOf(40 to 1.2, 64 to 0.6, 88 to 0.3, 52 to 0.005)) {
            val whole = s.synthesize(midi, dur, seed = midi.toLong(), damping = 0.994, brightnessDecay = 0.6)
            for (blocks in listOf(intArrayOf(1), intArrayOf(128), intArrayOf(7, 300, 1, 4096, 33))) {
                val streamed = stream(s.noteSource(midi, dur, seed = midi.toLong(), damping = 0.994, brightnessDecay = 0.6), whole.size, blocks)
                assertTrue(whole.contentEquals(streamed), "midi $midi dur $dur blocks ${blocks.toList()}")
            }
        }
    }

    @Test
    fun `the mixer plays a streamed voice sample-identical to the buffered one`() {
        val s = PluckedSynth(48000)
        fun render(src: VoiceSource): FloatArray {
            val m = VoiceMixer(48000, limiterLookaheadMs = 0.0)
            m.add(MixVoice(src, gain = 0.3f, delayFrames = 77))
            val l = FloatArray(30_000); val r = FloatArray(30_000)
            val bl = FloatArray(192); val br = FloatArray(192)
            var p = 0
            while (p < l.size) {
                val n = minOf(192, l.size - p)
                m.mixBlock(bl, br, n)
                System.arraycopy(bl, 0, l, p, n); System.arraycopy(br, 0, r, p, n)
                p += n
            }
            return l
        }
        val buffered = render(BufferSource(s.synthesize(57, 0.5, seed = 9L, brightnessDecay = 0.6)))
        val streamed = render(s.noteSource(57, 0.5, seed = 9L, brightnessDecay = 0.6))
        assertTrue(buffered.contentEquals(streamed))
    }

    @Test
    fun `a streaming voice holds only one period of state, not the whole note`() {
        // 10 s of E2 at 48 kHz would be a 480k-sample buffer; the source keeps one period.
        val src = PluckedSynth(48000).noteSource(40, 10.0)
        assertEquals(480_000, src.numSamples)
        val arrays = KarplusStrongSource::class.java.declaredFields
            .filter { it.type.isArray }
            .onEach { it.isAccessible = true }
            .map { java.lang.reflect.Array.getLength(it.get(src)) }
        assertTrue(arrays.isNotEmpty() && arrays.all { it < 1000 }, "per-voice arrays $arrays")
    }

    // --- Engine voice building (PitchedVoices): strum timing + per-timbre brightness ---

    @Test
    fun `chord voices land at exact strum frame offsets`() {
        val pv = PitchedVoices(48000)
        val notes = listOf(40, 45, 50, 55, 59, 64)
        val chord = pv.chord(notes, strumDelayMillis = 7, sustainMillis = 800, timbre = Timbre.Guitar,
            bassBoost = 0f, inst = null, voiceLevel = 1f, reverbSend = 0f, seedBase = 1L)
        val strum = pv.strumFrames(7)
        assertEquals(336, strum)
        assertEquals(notes.size, chord.size)
        chord.forEachIndexed { i, v -> assertEquals(strum * i, v.remainingDelay, "string $i onset") }
        // Gated timbre: each string's gate counts from its own onset.
        val soft = pv.chord(notes, 7, 600, Timbre.Soft, 0f, null, 1f, 0f, 1L)
        soft.forEachIndexed { i, v -> assertEquals(pv.gateFrames(Timbre.Soft, 600) + strum * i, v.releaseIn) }
    }

    @Test
    fun `addAllAndCap inserts a chord in one drain so every onset is exact on the mixer clock`() {
        val m = VoiceMixer(48000, limiterLookaheadMs = 0.0)
        val onsets = intArrayOf(0, 336, 672, 1008, 1344, 1680)
        // Levels 1, 2, 4, ... so the summed output identifies exactly which strings sound.
        val vs = onsets.mapIndexed { i, d ->
            MixVoice(BufferSource(FloatArray(4000) { 1f / 64f * (1 shl i) }), delayFrames = d,
                envelope = AmpEnvelope(48000, 0.0, 0.0))
        }
        m.addAllAndCap(vs, VoiceMixer.DEFAULT_MAX_VOICES)
        val out = FloatArray(2048)
        val l = FloatArray(128); val r = FloatArray(128)
        for (b in 0 until 16) { m.mixBlock(l, r, 128); System.arraycopy(l, 0, out, b * 128, 128) }
        val g = 0.70710678f / 64f
        for (f in out.indices) {
            var mask = 0
            for (i in onsets.indices) if (f >= onsets[i]) mask = mask or (1 shl i)
            assertEquals(mask * g, out[f], 1e-5f, "frame $f")
        }
    }

    @Test
    fun `Soft timbre carries its short brightness tau into the synth voice`() {
        assertEquals(PluckedSynth.DEFAULT_BRIGHTNESS_TAU_SEC, Timbre.Guitar.brightnessTauSec)
        assertEquals(Timbre.SOFT_BRIGHTNESS_TAU_SEC, Timbre.Soft.brightnessTauSec)
        assertTrue(Timbre.Soft.brightnessTauSec < Timbre.Guitar.brightnessTauSec)
        val pv = PitchedVoices(48000)
        val v = pv.note(64, 600, Timbre.Soft, inst = null, voiceLevel = 1f, reverbSend = 0f, seed = 5L)
        val src = v.source as KarplusStrongSource
        val got = FloatArray(src.numSamples).also { src.render(it, it.size) }
        val want = PluckedSynth(48000).synthesize(64, 0.6, 5L, Timbre.Soft.damping, Timbre.Soft.amplitude,
            PitchedVoices.SOFT_BRIGHTNESS_DECAY, Timbre.SOFT_BRIGHTNESS_TAU_SEC)
        assertTrue(want.contentEquals(got))
        // And the short tau really does darken the ending relative to the default.
        val dflt = PluckedSynth(48000).synthesize(64, 0.6, 5L, Timbre.Soft.damping, Timbre.Soft.amplitude,
            PitchedVoices.SOFT_BRIGHTNESS_DECAY)
        assertTrue(!want.contentEquals(dflt))
    }
}
