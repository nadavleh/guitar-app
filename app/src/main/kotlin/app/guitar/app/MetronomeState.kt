package app.guitar.app

import app.guitar.theory.Kv
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.guitar.audio.AudioEngine
import app.guitar.theory.StepSink
import app.guitar.theory.StepSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlin.math.roundToInt

/**
 * Standalone metronome: clicks [beatsPerBar] wood clicks per bar at [bpm], the
 * downbeat ("1") accented with a higher wood click. Mirror of chorect-web's
 * MetronomeState. Runs on the shared [app.guitar.theory.StepSequencer] (one step per
 * beat): sample-accurate on the engine's frame clock, horizon lookahead off the main
 * thread, and a stall skips missed beats instead of bursting them.
 */
class MetronomeState(
    private val audio: AudioEngine,
    private val scope: CoroutineScope,
) {
    var bpm by mutableStateOf(100)
        private set
    var beatsPerBar by mutableStateOf(4)
        private set
    var beatUnit by mutableStateOf(4)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    /** Beat currently sounding (0-based), or -1 when stopped. Drives the beat dots. */
    var currentBeat by mutableStateOf(-1)
        private set

    private var job: Job? = null
    private val click = synthClick(2000.0, 45)
    private val accentClick = synthClick(2800.0, 45)

    // Named changeBpm (not setBpm) to avoid clashing with the generated `bpm` setter.
    fun changeBpm(v: Int) { bpm = v.coerceIn(10, 300) }   // loop re-reads bpm each beat

    fun setTimeSignature(beats: Int, unit: Int) {
        beatsPerBar = beats.coerceIn(1, 12)
        beatUnit = unit
    }

    fun toggle() { if (isPlaying) stop() else start() }

    private val taps = TapTempo()
    fun tapTempo(nowMs: Long = System.currentTimeMillis()) { taps.tap(nowMs)?.let { bpm = it } }

    fun start() {
        if (isPlaying) return
        isPlaying = true
        job = scope.launchSequencer(audio, BeatSource(), playing = { isPlaying }, onCue = { currentBeat = it })
    }

    fun stop() {
        job?.cancel(); job = null
        isPlaying = false
        currentBeat = -1
    }

    fun release() = stop()

    /** One step per beat; the tempo and bar length are read live as each beat is queued. */
    private inner class BeatSource : StepSource<SeqHit, Int> {
        private var beat = 0
        override fun step(index: Long, onsetFrame: Double, sink: StepSink<SeqHit, Int>): Double {
            if (beat >= beatsPerBar) beat = 0
            sink.event(onsetFrame, if (beat == 0) SeqHit(accentClick, 1.0f) else SeqHit(click, 0.72f))
            sink.cue(onsetFrame, beat)    // the beat dot lights at the onset itself
            beat = (beat + 1) % beatsPerBar
            return 60.0 / bpm * audio.sampleRate
        }
    }

    private fun synthClick(freqHz: Double, ms: Int, sr: Int = audio.sampleRate): FloatArray {
        val n = sr * ms / 1000
        val buf = FloatArray(n)
        val w = 2.0 * Math.PI * freqHz / sr
        for (i in 0 until n) {
            val env = Math.exp(-6.0 * i / n)   // fast percussive decay
            buf[i] = (Math.sin(w * i) * env * 0.7).toFloat()
        }
        return buf
    }

    companion object {
        /** Time signatures offered (beatsPerBar to beatUnit). Cadence uses beatsPerBar. */
        val TIME_SIGNATURES = listOf(2 to 4, 3 to 4, 4 to 4, 5 to 4, 6 to 8, 7 to 8, 3 to 8, 12 to 8, 2 to 2)
    }

    // ---- Saved session (see Session.kt) ----
    fun exportSession(): String = Kv.encode(mapOf("bpm" to "$bpm", "beats" to "$beatsPerBar", "unit" to "$beatUnit"))
    fun importSession(raw: String) {
        val m = Kv.decode(raw)
        m["bpm"]?.toIntOrNull()?.let { bpm = it }
        m["beats"]?.toIntOrNull()?.let { beatsPerBar = it }
        m["unit"]?.toIntOrNull()?.let { beatUnit = it }
    }

}

/** Tap-tempo: average the intervals of the recent taps (2 s window, last 6). Shared by
 *  the metronome and the samba looper. */
class TapTempo {
    private val times = ArrayList<Long>()

    /** Record a tap; returns the tapped BPM (10..300) once two taps are in, else null. */
    fun tap(nowMs: Long): Int? {
        if (times.isNotEmpty() && nowMs - times.last() > 2000) times.clear()
        times.add(nowMs)
        while (times.size > 6) times.removeAt(0)
        if (times.size < 2) return null
        val avg = (times.last() - times.first()).toDouble() / (times.size - 1)
        return (60_000.0 / avg).roundToInt().coerceIn(10, 300)
    }
}
