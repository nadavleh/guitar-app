// Pure audio-session decisions (backend review D1/D3).
// Mirrors theory/src/commonMain/kotlin/app/guitar/theory/AudioSessionPolicy.kt; pinned by
// test/verify/audio.ts. Product decision: Chorect has NO background play. Anything
// that takes the output away (focus loss, headphones pulled, page hidden, AudioContext
// suspended / iOS "interrupted" / closed) stops every transport; the user presses Play again.

/** Platform-neutral audio-session events (Android: focus / BECOMING_NOISY / onStop;
 *  web: AudioContext `statechange` / document `visibilitychange`). */
export enum AudioSessionEvent {
  FocusLoss = "FocusLoss",
  FocusLossTransient = "FocusLossTransient",
  FocusLossTransientCanDuck = "FocusLossTransientCanDuck",
  FocusGain = "FocusGain",
  BecomingNoisy = "BecomingNoisy",
  Backgrounded = "Backgrounded",
  ConfigurationChange = "ConfigurationChange",
  Foregrounded = "Foregrounded",
  OutputInterrupted = "OutputInterrupted",
  OutputRunning = "OutputRunning",
}

/** What to do with the platform's audio focus after the transports changed. */
export enum FocusAction { Request = "Request", Abandon = "Abandon", None = "None" }

export const AudioSessionPolicy = {
  /** True when `event` must stop every running transport. */
  stopsTransports(event: AudioSessionEvent): boolean {
    switch (event) {
      case AudioSessionEvent.FocusLoss:
      case AudioSessionEvent.FocusLossTransient:
      case AudioSessionEvent.BecomingNoisy:
      case AudioSessionEvent.Backgrounded:
      case AudioSessionEvent.OutputInterrupted:
        return true;
      default:
        return false;
    }
  },

  /** Hold focus exactly while something plays. */
  focusAction(anyPlaying: boolean, holdsFocus: boolean): FocusAction {
    if (anyPlaying && !holdsFocus) return FocusAction.Request;
    if (!anyPlaying && holdsFocus) return FocusAction.Abandon;
    return FocusAction.None;
  },

  /** Map a WebAudio `AudioContext.state` string (incl. Safari's "interrupted"). */
  eventForContextState(state: string): AudioSessionEvent {
    return state === "running" ? AudioSessionEvent.OutputRunning : AudioSessionEvent.OutputInterrupted;
  },

  /** Map page / Activity visibility. */
  eventForVisibility(visible: boolean): AudioSessionEvent {
    return visible ? AudioSessionEvent.Foregrounded : AudioSessionEvent.Backgrounded;
  },
} as const;
