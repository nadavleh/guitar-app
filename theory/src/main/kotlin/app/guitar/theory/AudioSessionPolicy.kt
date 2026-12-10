package app.guitar.theory

/**
 * Platform-neutral audio-session events: things the OS / browser does to our audio
 * output that the app must react to. Android maps AudioManager focus changes,
 * ACTION_AUDIO_BECOMING_NOISY and Activity.onStop onto these; the web maps
 * AudioContext `statechange` and document `visibilitychange` (TS twin:
 * chorect-web/src/theory/audioSessionPolicy.ts).
 */
enum class AudioSessionEvent {
    /** Another app took audio focus for good (music app started). */
    FocusLoss,
    /** Focus lost for a while (phone call, voice assistant). */
    FocusLossTransient,
    /** Focus lost to a short sound that only asks us to duck (navigation prompt). */
    FocusLossTransientCanDuck,
    /** Focus came back. */
    FocusGain,
    /** Headphones unplugged / BT dropped: output is about to move to the speaker. */
    BecomingNoisy,
    /** The app went to the background (Activity.onStop, page hidden). */
    Backgrounded,
    /** The Activity is only being recreated for a configuration change. */
    ConfigurationChange,
    /** The app came back to the foreground. */
    Foregrounded,
    /** AudioContext left `running` (suspended / iOS `interrupted` / closed). */
    OutputInterrupted,
    /** AudioContext is `running` again. */
    OutputRunning,
}

/** What to do with the platform's audio focus after the transports changed. */
enum class FocusAction { Request, Abandon, None }

/**
 * The pure decisions behind audio-focus / interruption handling (backend review D1/D3).
 * Product decision: Chorect has NO background play. Anything that takes the output
 * away (focus loss, headphones pulled, app backgrounded, context interrupted) stops
 * every transport, and the user presses Play again. Ducking is left to the system.
 */
object AudioSessionPolicy {

    /** True when [event] must stop every running transport (loopers, metronome,
     *  blocks, rhythm, chord loop, ear-training loops, cavaquinho progression, CAGED). */
    fun stopsTransports(event: AudioSessionEvent): Boolean = when (event) {
        AudioSessionEvent.FocusLoss,
        AudioSessionEvent.FocusLossTransient,
        AudioSessionEvent.BecomingNoisy,
        AudioSessionEvent.Backgrounded,
        AudioSessionEvent.OutputInterrupted -> true
        AudioSessionEvent.FocusLossTransientCanDuck, // the system ducks USAGE_MEDIA for us
        AudioSessionEvent.FocusGain,
        AudioSessionEvent.ConfigurationChange,        // state survives in the ViewModel
        AudioSessionEvent.Foregrounded,
        AudioSessionEvent.OutputRunning -> false
    }

    /** Hold focus exactly while something plays: request it on the first start,
     *  abandon it once everything has stopped, otherwise leave it alone. */
    fun focusAction(anyPlaying: Boolean, holdsFocus: Boolean): FocusAction = when {
        anyPlaying && !holdsFocus -> FocusAction.Request
        !anyPlaying && holdsFocus -> FocusAction.Abandon
        else -> FocusAction.None
    }

    /** Map a WebAudio `AudioContext.state` string (incl. Safari's `interrupted`). */
    fun eventForContextState(state: String): AudioSessionEvent =
        if (state == "running") AudioSessionEvent.OutputRunning else AudioSessionEvent.OutputInterrupted

    /** Map page / Activity visibility. */
    fun eventForVisibility(visible: Boolean): AudioSessionEvent =
        if (visible) AudioSessionEvent.Foregrounded else AudioSessionEvent.Backgrounded
}
