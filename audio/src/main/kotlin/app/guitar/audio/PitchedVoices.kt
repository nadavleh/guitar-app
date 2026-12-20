package app.guitar.audio

/**
 * Builds the mixer voices for the melodic bus ([AudioTrackEngine.playNote] / [AudioTrackEngine.playChord]).
 * Pure (no Android API) so the voice parameters — strum onsets above all — are unit-testable.
 *
 * Every synth voice is a streaming [KarplusStrongSource] (A4): building one costs one period of
 * excitation, so the caller can hand the voices to the mixer at once instead of rendering whole
 * notes first, and a chord goes in as ONE mixer command with exact `strumFrames * i` onsets.
 */
internal class PitchedVoices(private val sampleRate: Int) {
    private val synth = PluckedSynth(sampleRate)

    /** One note. [inst] non-null = sampled voice (synth params folded into gain). */
    fun note(
        midiNote: Int,
        durationMillis: Int,
        timbre: Timbre,
        inst: SampleInstrument?,
        voiceLevel: Float,
        reverbSend: Float,
        seed: Long,
    ): MixVoice {
        val source: VoiceSource = inst?.let { SampleSource(it, midiNote) } ?: synth.noteSource(
            midiNote = midiNote,
            durationSec = durationMillis / 1000.0,
            seed = seed,
            damping = timbre.damping,
            amplitude = timbre.amplitude,
            brightnessDecay = brightnessFor(timbre),
            brightnessTauSec = timbre.brightnessTauSec,
        )
        // Samples ignore the synth's amplitude param, so map it to voice gain (0.6 = the
        // Timbre default = unity) — keeps per-timbre level differences audible on samples.
        val gain = if (inst != null) (timbre.amplitude / 0.6).toFloat() * voiceLevel else voiceLevel
        // A synth note ends (with its own fade) at durationMillis anyway; only a sample,
        // which would ring to its natural end, needs the gate.
        val gate = if (inst != null) gateFrames(timbre, durationMillis) else -1
        return voice(source, gain, 0, Panner.forMidi(midiNote), reverbSend, timbre.releaseMs, gate)
    }

    /** A tone at an exact frequency (the tuner's reference; honours the A4 setting). */
    fun frequency(
        freqHz: Double,
        durationMillis: Int,
        timbre: Timbre,
        inst: SampleInstrument?,
        voiceLevel: Float,
        reverbSend: Float,
        seed: Long,
    ): MixVoice {
        val source: VoiceSource = inst?.let { SampleSource.forFrequency(it, freqHz) } ?: synth.source(
            freqHz = freqHz,
            durationSec = durationMillis / 1000.0,
            seed = seed,
            damping = timbre.damping,
            amplitude = timbre.amplitude,
            brightnessDecay = GUITAR_BRIGHTNESS_DECAY,
            brightnessTauSec = timbre.brightnessTauSec,
        )
        val gain = if (inst != null) (timbre.amplitude / 0.6).toFloat() * voiceLevel else voiceLevel
        return voice(source, gain, 0, 0.0, reverbSend, timbre.releaseMs, -1)
    }

    /**
     * A strummed chord: voice i starts exactly `strumFrames * i` frames after voice 0 on the
     * mixer clock. Invalid MIDI notes are dropped. Bass emphasis: lowest note ×(1+bassBoost),
     * tapering to ×1 at the top note. Seeds are `seedBase + i` (fresh noise per string).
     * [noteGains] (index-aligned with [midiNotes], null = all 1) scales single notes (D5).
     */
    fun chord(
        midiNotes: List<Int>,
        strumDelayMillis: Int,
        sustainMillis: Int,
        timbre: Timbre,
        bassBoost: Float,
        inst: SampleInstrument?,
        voiceLevel: Float,
        reverbSend: Float,
        seedBase: Long,
        noteGains: List<Float>? = null,
    ): List<MixVoice> {
        // Per-note level multipliers travel with their note through the range filter.
        val keep = midiNotes.indices.filter { midiNotes[it] in 0..127 }
        val notes = keep.map { midiNotes[it] }
        val mult = keep.map { noteGains?.getOrNull(it) ?: 1f }
        if (notes.isEmpty() || sustainMillis <= 0) return emptyList()
        val strumFrames = strumFrames(strumDelayMillis)
        val gain = (1.0 / kotlin.math.sqrt(notes.size.toDouble())).toFloat()
        val minMidi = notes.min(); val maxMidi = notes.max()
        val span = (maxMidi - minMidi).coerceAtLeast(1)
        // Samples ignore the synth's amplitude param, so fold it into the voice gain
        // (0.6 = the Timbre default = unity); synth voices already bake it in.
        val voiceGain = (if (inst != null) (gain * timbre.amplitude / 0.6).toFloat() else gain) * voiceLevel
        val gate = gateFrames(timbre, sustainMillis)
        val sustainSec = sustainMillis / 1000.0
        val brightness = brightnessFor(timbre)
        return notes.mapIndexed { i, midi ->
            val boost = 1f + bassBoost * ((maxMidi - midi).toFloat() / span)
            val source: VoiceSource = if (inst != null) SampleSource(inst, midi)
                else synth.noteSource(midi, sustainSec, seedBase + i, timbre.damping, timbre.amplitude,
                    brightnessDecay = brightness, brightnessTauSec = timbre.brightnessTauSec)
            val onset = strumFrames * i
            voice(source, voiceGain * boost * mult[i], onset, Panner.forMidi(midi), reverbSend, timbre.releaseMs,
                if (gate >= 0) gate + onset else -1)
        }
    }

    /** Strum spacing in frames for [strumDelayMillis] (never negative). */
    fun strumFrames(strumDelayMillis: Int): Int = (sampleRate * strumDelayMillis / 1000).coerceAtLeast(0)

    /** Any source as a melodic voice: 3 ms attack declick, [releaseMs] release, pitched bus. */
    fun voice(
        source: VoiceSource,
        gain: Float,
        delayFrames: Int,
        pan: Double,
        reverbSend: Float,
        releaseMs: Int,
        releaseAfterFrames: Int,
    ): MixVoice = MixVoice(
        source, gain, delayFrames, AmpEnvelope(sampleRate, 3.0, releaseMs.toDouble()),
        pan, reverbSend, chokeKey = null, group = AudioEngine.PITCHED_GROUP,
    ).also { if (releaseAfterFrames >= 0) it.releaseIn = releaseAfterFrames }

    /** Frames after which a [Timbre.gated] voice is released (-1 = let it ring). */
    fun gateFrames(timbre: Timbre, durationMillis: Int): Int =
        if (timbre.gated) (sampleRate.toLong() * durationMillis / 1000).toInt() else -1

    companion object {
        // Dual-rate KS damping (M6): < 1.0 makes high harmonics decay faster than the
        // fundamental over the note — bright attack, warmer tail. 1.0 = uniform decay
        // (PluckedSynth's own default, used by tests that need reproducible behavior).
        const val GUITAR_BRIGHTNESS_DECAY = 0.6
        const val SOFT_BRIGHTNESS_DECAY = 0.25

        /** Gated voices lose their high harmonics faster — a rounder, softer tone. */
        fun brightnessFor(timbre: Timbre): Double =
            if (timbre.gated) SOFT_BRIGHTNESS_DECAY else GUITAR_BRIGHTNESS_DECAY
    }
}
