package app.guitar.audio

import kotlin.math.sqrt

/**
 * Per-note level multipliers for [AudioEngine.playChordAt]'s `noteGains` (review D5).
 * Mirror of chorect-web `src/audio/chordGains.ts`.
 */
object ChordGains {
    /** The chord bus's bass emphasis for [midi] in a voicing spanning [minMidi]..[maxMidi]
     *  (same formula as [PitchedVoices.chord]). */
    fun bassBoost(midi: Int, minMidi: Int, maxMidi: Int, bassBoost: Float): Float =
        1f + bassBoost * ((maxMidi - midi).toFloat() / (maxMidi - minMidi).coerceAtLeast(1))

    /**
     * Gains that make ONE strummed chord sound like the old two-call "tonic boost": the
     * note at [tonicIdx] as loud as a lone note at [tonicAmp], every other note as loud as
     * it was in a chord of the remaining notes at [chordAmp]. Sending one chord keeps the
     * strum spacing intact (the tonic used to sound together with the next string).
     */
    fun tonicEmphasis(midis: List<Int>, tonicIdx: Int, bassBoost: Float, tonicAmp: Double, chordAmp: Double): List<Float> {
        val n = midis.size
        if (n == 0 || tonicIdx !in midis.indices) return List(n) { 1f }
        val lo = midis.min()
        val hi = midis.max()
        val rest = midis.filterIndexed { i, _ -> i != tonicIdx }
        val rLo = rest.minOrNull() ?: lo
        val rHi = rest.maxOrNull() ?: hi
        return midis.mapIndexed { i, m ->
            val all = bassBoost(m, lo, hi, bassBoost)
            if (i == tonicIdx) (tonicAmp / chordAmp * sqrt(n.toDouble()) / all).toFloat()
            else (sqrt(n.toDouble() / (n - 1)) * bassBoost(m, rLo, rHi, bassBoost) / all).toFloat()
        }
    }
}
