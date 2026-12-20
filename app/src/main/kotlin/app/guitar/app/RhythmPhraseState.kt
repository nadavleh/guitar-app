package app.guitar.app

import app.guitar.theory.Kv
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.guitar.audio.AudioEngine
import app.guitar.theory.RhythmPhrase
import app.guitar.theory.RhythmPhrases
import app.guitar.theory.StepSink
import app.guitar.theory.StepSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/**
 * Generates & loops a multi-bar rhythmic phrase (see [RhythmPhrases]). Plays a
 * synthesized woodblock click on each onset (bar downbeats accented) and publishes
 * [currentSlot] to drive the notation + drum-grid playheads. Runs on the shared
 * [app.guitar.theory.StepSequencer] (one step per 16th slot), like the drum machine.
 */
class RhythmPhraseState(
    private val audio: AudioEngine,
    private val scope: CoroutineScope,
) {
    var bars by mutableStateOf(2)
        private set
    var beatsPerBar by mutableStateOf(2)   // time signature N/4
        private set
    var bpm by mutableStateOf(30)
        private set
    var phrase by mutableStateOf<RhythmPhrase?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var currentSlot by mutableStateOf(-1)   // playhead; -1 when stopped
        private set

    private var job: Job? = null
    private var onsetAccent: Map<Int, Boolean> = emptyMap()

    private val click = synthClick(2000.0, 45)
    private val accentClick = synthClick(2800.0, 45)
    private val mClick = synthClick(1000.0, 45)
    private val mAccent = synthClick(1400.0, 45)

    /** Background metronome: soft, LOWER-pitched clicks on the beats (higher of
     *  the two on bar downbeats) so it reads under the phrase's woodblock. */
    var metronomeOn by mutableStateOf(false)
        private set
    fun toggleMetronome() { metronomeOn = !metronomeOn }

    fun generate() {
        stop()
        val p = RhythmPhrases.generatePhrase(bars, beatsPerBar, kotlin.random.Random.Default)
        phrase = p
        onsetAccent = p.onsets().associate { it.slot to it.accent }
    }

    // Named change* (not set*) to avoid clashing with the generated property setters.
    fun changeBars(v: Int) { bars = v.coerceIn(RhythmPhrases.MIN_BARS, RhythmPhrases.MAX_BARS); generate() }
    fun changeBeatsPerBar(v: Int) { if (v in RhythmPhrases.TIME_SIGNATURES) { beatsPerBar = v; generate() } }
    fun changeBpm(v: Int) { bpm = v.coerceIn(10, 300) }   // loop re-reads bpm each slot

    fun toggle() { if (isPlaying) stop() else start() }

    fun start() {
        val p = phrase ?: run { generate(); phrase } ?: return
        if (isPlaying) return
        isPlaying = true
        job = scope.launchSequencer(audio, PhraseSource(p), playing = { isPlaying }, onCue = { currentSlot = it })
    }

    fun stop() {
        job?.cancel(); job = null
        isPlaying = false
        currentSlot = -1
    }

    /** One step per 16th slot of [p]; tempo and the metronome switch are read live. */
    private inner class PhraseSource(private val p: RhythmPhrase) : StepSource<SeqHit, Int> {
        override fun step(index: Long, onsetFrame: Double, sink: StepSink<SeqHit, Int>): Double {
            val slot = (index % p.totalSlots).toInt()
            when (onsetAccent[slot]) {
                true -> sink.event(onsetFrame, SeqHit(accentClick, 1.0f))
                false -> sink.event(onsetFrame, SeqHit(click, 0.72f))
                null -> {}
            }
            // Background metronome on the beats (soft; bar downbeats slightly higher).
            if (metronomeOn && slot % RhythmPhrases.SLOTS_PER_BEAT == 0) {
                val bar = slot % (p.beatsPerBar * RhythmPhrases.SLOTS_PER_BEAT) == 0
                sink.event(onsetFrame, if (bar) SeqHit(mAccent, 0.55f) else SeqHit(mClick, 0.4f))
            }
            sink.cue(onsetFrame, slot)
            return (60.0 / bpm) / RhythmPhrases.SLOTS_PER_BEAT * audio.sampleRate
        }
    }

    private fun synthClick(freqHz: Double, ms: Int, sr: Int = audio.sampleRate): FloatArray {
        val n = sr * ms / 1000
        val buf = FloatArray(n)
        val w = 2.0 * Math.PI * freqHz / sr
        for (i in 0 until n) {
            val env = Math.exp(-6.0 * i / n)
            buf[i] = (Math.sin(w * i) * env * 0.7).toFloat()
        }
        return buf
    }

    // ---- Saved session (see Session.kt) ----
    fun exportSession(): String = Kv.encode(mapOf(
        "bars" to "$bars", "beats" to "$beatsPerBar", "bpm" to "$bpm", "metro" to Kv.b(metronomeOn)))
    fun importSession(raw: String) {
        val m = Kv.decode(raw)
        m["bars"]?.toIntOrNull()?.let { bars = it }
        m["beats"]?.toIntOrNull()?.let { beatsPerBar = it }
        m["bpm"]?.toIntOrNull()?.let { bpm = it }
        Kv.bool(m["metro"])?.let { metronomeOn = it }
    }

}
