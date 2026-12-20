// Area "lifecycle": audio-session decisions (backend review D1/D3), pinned against
// the Kotlin AudioSessionPolicyTest. Run alone: npm run verify -- lifecycle

import { AudioSessionEvent, AudioSessionPolicy, FocusAction } from "../../src/theory";
import { check } from "./harness";

export function run(): void {
  const stopping: readonly AudioSessionEvent[] = [
    AudioSessionEvent.FocusLoss, AudioSessionEvent.FocusLossTransient,
    AudioSessionEvent.BecomingNoisy, AudioSessionEvent.Backgrounded,
    AudioSessionEvent.OutputInterrupted,
  ];
  for (const e of stopping) check(`${e} stops every transport`, AudioSessionPolicy.stopsTransports(e));

  const keeping: readonly AudioSessionEvent[] = [
    AudioSessionEvent.FocusLossTransientCanDuck, AudioSessionEvent.FocusGain,
    AudioSessionEvent.ConfigurationChange, AudioSessionEvent.Foregrounded,
    AudioSessionEvent.OutputRunning,
  ];
  for (const e of keeping) check(`${e} keeps playing`, !AudioSessionPolicy.stopsTransports(e));

  check("focus: playing without focus -> Request", AudioSessionPolicy.focusAction(true, false) === FocusAction.Request);
  check("focus: playing with focus -> None", AudioSessionPolicy.focusAction(true, true) === FocusAction.None);
  check("focus: stopped with focus -> Abandon", AudioSessionPolicy.focusAction(false, true) === FocusAction.Abandon);
  check("focus: stopped without focus -> None", AudioSessionPolicy.focusAction(false, false) === FocusAction.None);

  check("context running -> OutputRunning",
    AudioSessionPolicy.eventForContextState("running") === AudioSessionEvent.OutputRunning);
  for (const s of ["suspended", "interrupted", "closed"]) {
    check(`context ${s} -> OutputInterrupted`,
      AudioSessionPolicy.eventForContextState(s) === AudioSessionEvent.OutputInterrupted);
  }
  check("hidden -> Backgrounded", AudioSessionPolicy.eventForVisibility(false) === AudioSessionEvent.Backgrounded);
  check("visible -> Foregrounded", AudioSessionPolicy.eventForVisibility(true) === AudioSessionEvent.Foregrounded);
}
