package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pins the audio-focus / interruption decisions (backend review D1, D3). The web twin
 *  (chorect-web/src/theory/audioSessionPolicy.ts) is pinned by test/verify/lifecycle.ts. */
@Tag("audio")
class AudioSessionPolicyTest {

    @Test fun `events that take the output away stop every transport`() {
        for (e in listOf(
            AudioSessionEvent.FocusLoss, AudioSessionEvent.FocusLossTransient,
            AudioSessionEvent.BecomingNoisy, AudioSessionEvent.Backgrounded,
            AudioSessionEvent.OutputInterrupted,
        )) assertTrue(AudioSessionPolicy.stopsTransports(e), "$e should stop")
    }

    @Test fun `ducking, regaining and config changes keep playing`() {
        for (e in listOf(
            AudioSessionEvent.FocusLossTransientCanDuck, AudioSessionEvent.FocusGain,
            AudioSessionEvent.ConfigurationChange, AudioSessionEvent.Foregrounded,
            AudioSessionEvent.OutputRunning,
        )) assertFalse(AudioSessionPolicy.stopsTransports(e), "$e should not stop")
    }

    @Test fun `focus is held exactly while something plays`() {
        assertEquals(FocusAction.Request, AudioSessionPolicy.focusAction(anyPlaying = true, holdsFocus = false))
        assertEquals(FocusAction.None, AudioSessionPolicy.focusAction(anyPlaying = true, holdsFocus = true))
        assertEquals(FocusAction.Abandon, AudioSessionPolicy.focusAction(anyPlaying = false, holdsFocus = true))
        assertEquals(FocusAction.None, AudioSessionPolicy.focusAction(anyPlaying = false, holdsFocus = false))
    }

    @Test fun `every non-running context state counts as an interruption`() {
        assertEquals(AudioSessionEvent.OutputRunning, AudioSessionPolicy.eventForContextState("running"))
        for (s in listOf("suspended", "interrupted", "closed"))
            assertEquals(AudioSessionEvent.OutputInterrupted, AudioSessionPolicy.eventForContextState(s))
    }

    @Test fun `hidden page or stopped activity is backgrounded`() {
        assertEquals(AudioSessionEvent.Backgrounded, AudioSessionPolicy.eventForVisibility(false))
        assertEquals(AudioSessionEvent.Foregrounded, AudioSessionPolicy.eventForVisibility(true))
    }
}
