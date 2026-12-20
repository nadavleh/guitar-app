package app.guitar.audio

/** One recorded pitch of a sampled instrument (mono float PCM at the engine rate). */
class GuitarSample(val rootMidi: Int, val samples: FloatArray)

/** A loaded multisample bank. [samples] are sorted by rootMidi at construction. */
class SampleInstrument(val id: String, samples: List<GuitarSample>) {
    private val sorted = samples.sortedBy { it.rootMidi }
    init { require(sorted.isNotEmpty()) { "instrument $id has no samples" } }

    /** Recorded pitch whose root is closest to [midi]; ties resolve to the lower root. */
    fun nearest(midi: Int): GuitarSample {
        var best = sorted[0]
        var bestDist = kotlin.math.abs(midi - best.rootMidi)
        for (i in 1 until sorted.size) {
            val d = kotlin.math.abs(midi - sorted[i].rootMidi)
            if (d < bestDist) { best = sorted[i]; bestDist = d }   // strict < keeps the lower root on ties
        }
        return best
    }
}

/** Pitch-shifts a recorded pitch by playback-rate resampling, pulled block-wise by the
 *  mixer. Mono. Interpolation is a 4-point Catmull-Rom cubic (the same kernel the WAV
 *  decoder uses): linear interpolation audibly dulls and roughens the shifted tone.
 *
 *  Build it with the (instrument, MIDI note) constructor for equal-tempered notes, or
 *  with [forFrequency] for an exact pitch (the tuner's reference tone honours the A4
 *  setting, which a MIDI note number cannot express). */
class SampleSource private constructor(root: GuitarSample, private val rate: Double) : VoiceSource {
    /** The nearest recorded pitch to [targetMidi], retuned to it. */
    constructor(inst: SampleInstrument, targetMidi: Int) : this(inst.nearest(targetMidi), targetMidi)

    private constructor(root: GuitarSample, targetMidi: Int) : this(root, pitchRate(targetMidi, root.rootMidi))

    private val buf = root.samples
    private var pos = 0.0

    override fun render(out: FloatArray, count: Int): Int {
        var produced = 0
        val last = buf.size - 1
        while (produced < count) {
            val i = pos.toInt()
            if (i >= last) {
                // Emit the final sample at most once, then finish. (Setting pos to the end
                // avoids re-emitting the tail on sub-unity rates, i.e. notes below the root.)
                if (i == last) out[produced++] = buf[last]
                pos = buf.size.toDouble()
                break
            }
            val t = (pos - i).toFloat()
            val y0 = buf[if (i > 0) i - 1 else 0]
            val y1 = buf[i]
            val y2 = buf[i + 1]
            val y3 = buf[if (i + 2 <= last) i + 2 else last]
            out[produced++] = catmullRom(y0, y1, y2, y3, t)
            pos += rate
        }
        return produced
    }

    override val isFinished: Boolean get() = pos.toInt() >= buf.size

    companion object {
        fun pitchRate(target: Int, root: Int): Double = Math.pow(2.0, (target - root) / 12.0)

        /** Equal-tempered frequency of [midi] at A4 = 440 Hz — the tuning the bank was recorded in. */
        fun midiToFreq(midi: Int): Double = 440.0 * Math.pow(2.0, (midi - 69) / 12.0)

        /** Playback rate that retunes a recording at [rootMidi] to exactly [freqHz]. */
        fun frequencyRate(freqHz: Double, rootMidi: Int): Double = freqHz / midiToFreq(rootMidi)

        /** A source sounding exactly [freqHz] (not rounded to the nearest MIDI note): the
         *  recording nearest that pitch, played at `freqHz / midiToFreq(root)`. */
        fun forFrequency(inst: SampleInstrument, freqHz: Double): SampleSource {
            val midi = Math.round(69 + 12 * (Math.log(freqHz / 440.0) / Math.log(2.0))).toInt().coerceIn(0, 127)
            val root = inst.nearest(midi)
            return SampleSource(root, frequencyRate(freqHz, root.rootMidi))
        }

        /** 4-point Catmull-Rom cubic between [y1] and [y2] at fraction [t]. */
        internal fun catmullRom(y0: Float, y1: Float, y2: Float, y3: Float, t: Float): Float {
            val a = -0.5f * y0 + 1.5f * y1 - 1.5f * y2 + 0.5f * y3
            val b = y0 - 2.5f * y1 + 2f * y2 - 0.5f * y3
            val c = -0.5f * y0 + 0.5f * y2
            return ((a * t + b) * t + c) * t + y1
        }
    }
}
