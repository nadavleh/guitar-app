package app.guitar.app

import android.app.Application
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.guitar.audio.AudioRates
import app.guitar.audio.AudioTrackEngine
import app.guitar.audio.WavDecoder
import app.guitar.theory.AudioSessionEvent
import app.guitar.theory.AudioSessionPolicy
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Hosts [AppState] and the audio engine across Activity recreation (backend review D2):
 * a dark-mode / font-scale / density / locale change used to recreate the Activity,
 * close the engine and lose an ear-training challenge in progress or unsaved looper
 * edits. Everything that belongs to the state lives here and is released in [onCleared]:
 * the engine, the headphone/speaker route watcher, the car-mode voice and the audio
 * focus / becoming-noisy session (D1).
 *
 * AppState's coroutines run on [viewModelScope] (Dispatchers.Main.immediate) — the
 * same main thread the old rememberCoroutineScope used, so the drum looper's scheduler
 * keeps its timing behaviour.
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {

    // Native output rate → Android grants the low-latency path instead of resampling.
    val audio = AudioTrackEngine(AudioRates.outputRate(app), AudioRates.framesPerBuffer(app))

    val repo = SettingsRepository(app)

    /** Car-mode chord voice, started on the first thing that asks to speak (a device
     *  with no TTS engine pays nothing). TextToSpeech binds a service: closed in onCleared. */
    private var speaker: Speaker? = null

    /** Phone speaker → automatic bass shelf; headphones / BT / USB → flat. */
    private val outputRoute = OutputRoute(app) { onSpeaker ->
        audio.setSpeakerBassBoost(onSpeaker)
    }.also { it.start() }

    val state: AppState = AppState(
        repo = repo,
        scope = viewModelScope,
        audio = audio,
        // Bundled drum one-shots (assets/drums/<instrument>_<voice>.wav), decoded at the
        // ENGINE's rate (WavDecoder resamples) — a fixed 44.1 kHz on a 48 kHz engine would
        // play every drum ~8.8% sharp. Null → SambaLooperState falls back to the synth.
        drumSampleLoader = { inst, voice ->
            // Duplicated tracks ("surdo#2") share their base instrument's samples.
            val name = "drums/${inst.id.substringBefore('#')}_$voice.wav"
            runCatching { app.assets.open(name).use { it.readBytes() } }
                .getOrNull()?.let { WavDecoder.decode(it, audio.sampleRate) }
        },
        // Bundled guitar sample bank (assets/guitar/<inst>.json + wavs); null → synth.
        guitarBankLoader = { inst ->
            GuitarBankLoader.load(inst, audio.sampleRate) { path ->
                runCatching { app.assets.open(path).use { it.readBytes() } }.getOrNull()
            }
        },
        speak = { text, volume ->
            if (text.isEmpty()) speaker?.stop()
            else (speaker ?: Speaker(app).also { speaker = it }).say(text, volume)
        },
    )

    private val audioSession = AudioSession(app, ::onAudioSessionEvent).also { it.start() }

    init {
        // Hold audio focus exactly while something plays.
        viewModelScope.launch {
            snapshotFlow { state.anyTransportPlaying }
                .distinctUntilChanged()
                .collect { audioSession.update(it) }
        }
    }

    /** Focus loss, headphones pulled, app backgrounded: stop when the policy says so. */
    fun onAudioSessionEvent(event: AudioSessionEvent) {
        if (AudioSessionPolicy.stopsTransports(event)) state.stopAllTransports()
    }

    override fun onCleared() {
        state.stopAllTransports()
        audio.stop()
        audioSession.stop()
        outputRoute.stop()
        audio.close()
        speaker?.close()
        speaker = null
        super.onCleared()
    }
}
