package app.guitar.audio

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Review F4: the FFT difference function must keep the tuner's accuracy. Every E from
 *  E2 to E6 (and a semitone grid in between) is found within ±1 cent. */
@Tag("audio")
class PitchDetectorAccuracyTest {

    private fun sine(freq: Double, sr: Int, n: Int, phase: Double = 0.3): FloatArray {
        val w = 2.0 * Math.PI * freq / sr
        return FloatArray(n) { (0.5 * sin(w * it + phase)).toFloat() }
    }

    private fun cents(got: Float, want: Double) = 1200.0 * ln(got / want) / ln(2.0)

    @Test fun `E2 to E6 within 1 cent at 44100 and 48000`() {
        for (sr in listOf(44100, 48000)) {
            val pd = PitchDetector(sampleRate = sr)
            for (midi in 40..88) {               // E2 .. E6, every semitone
                val f = 440.0 * 2.0.pow((midi - 69) / 12.0)
                val got = assertNotNull(pd.detect(sine(f, sr, 4096)), "midi $midi @ $sr")
                val c = cents(got, f)
                assertTrue(abs(c) <= 1.0, "midi $midi @ $sr: $got Hz vs $f Hz = ${"%.3f".format(c)} cents")
            }
        }
    }
}
