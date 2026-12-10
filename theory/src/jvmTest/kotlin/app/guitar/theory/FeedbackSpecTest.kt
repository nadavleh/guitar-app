package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Haptics + motion spec (GUI_DESIGN.md §5) and the source rules that keep it honest on
 *  both platforms. Web twin: chorect-web/test/verify/feedback.ts. */
@Tag("gui")
class FeedbackSpecTest {

    @Test fun `motion constants match the design table`() {
        assertEquals(180, MotionSpec.ANSWER_PULSE_MS)
        assertEquals(1.04f, MotionSpec.ANSWER_PULSE_SCALE)
        assertEquals(240, MotionSpec.ANSWER_SHAKE_MS)
        assertEquals(3, MotionSpec.ANSWER_SHAKE_CYCLES)
        assertEquals(4f, MotionSpec.ANSWER_SHAKE_DP)
        assertEquals(90, MotionSpec.CELL_POP_MS)
        assertEquals(0.85f, MotionSpec.CELL_POP_FROM)
        assertEquals(300, MotionSpec.PROGRESS_TWEEN_MS)
        assertEquals(100, MotionSpec.SELECTION_TWEEN_MS)
        assertEquals(160, MotionSpec.REVEAL_FADE_MS)
    }

    @Test fun `reduced motion follows the switch or the OS scale`() {
        assertFalse(MotionSpec.reduced(false, 1f))
        assertTrue(MotionSpec.reduced(true, 1f))
        assertTrue(MotionSpec.reduced(false, 0f))
        assertFalse(MotionSpec.reduced(false, 0.5f))
    }

    @Test fun `shake rests at both ends and stays within 4 dp`() {
        assertEquals(0f, MotionSpec.shakeOffset(0f), 1e-6f)
        assertEquals(0f, MotionSpec.shakeOffset(1f), 1e-5f)
        var max = 0f
        var crossings = 0
        var prev = 0f
        for (i in 1..1000) {
            val v = MotionSpec.shakeOffset(i / 1000f)
            max = maxOf(max, abs(v))
            if (prev > 0f && v <= 0f || prev < 0f && v >= 0f) crossings++
            prev = v
        }
        assertTrue(max <= 4f && max > 2f, "amplitude $max")
        assertEquals(6, crossings, "3 cycles = 6 zero crossings (counting the rest at t = 1)")
    }

    @Test fun `pulse peaks at 1_04 halfway`() {
        assertEquals(1f, MotionSpec.pulseScale(0f), 1e-6f)
        assertEquals(1.04f, MotionSpec.pulseScale(0.5f), 1e-5f)
        assertEquals(1f, MotionSpec.pulseScale(1f), 1e-5f)
    }

    @Test fun `tuner confirms once per entry with hysteresis`() {
        val e = InTuneEdge()
        assertFalse(e.update(null))
        assertFalse(e.update(20f))
        assertTrue(e.update(4f))           // enters
        assertFalse(e.update(-3f))         // still in
        assertFalse(e.update(6.5f))        // jitter past ±5 but inside the 8 ¢ exit band
        assertFalse(e.update(4.9f))        // no second fire for the jitter
        assertFalse(e.update(12f))         // leaves
        assertTrue(e.update(-5f))          // re-entry fires again
        assertFalse(e.update(null))        // silence leaves
        assertTrue(e.update(0f))
    }

    @Test fun `verdict edge fires once per newly judged answer`() {
        val v = VerdictEdge()
        assertNull(v.update(listOf(null, null, null, null)))
        assertEquals(HapticKind.Confirm, v.update(listOf(true, null, null, null)))
        assertNull(v.update(listOf(true, null, null, null)))          // recomposition: no refire
        assertEquals(HapticKind.Reject, v.update(listOf(true, false, true, null)))
        assertNull(v.update(listOf(null, null, null, null)))          // reset (next question)
        assertEquals(HapticKind.Confirm, v.update(listOf(true, true, true, true)))
        assertEquals(HapticKind.Reject, VerdictEdge().update(listOf(false)))
    }

    // ---- source rules ----

    private val appDir = File("../app/src/main/kotlin/app/guitar/app")
    private val audioDir = File("../audio/src/main/kotlin")
    private val webApp = File("../chorect-web/src/app")
    private val webAudio = File("../chorect-web/src/audio")

    @Test fun `haptics go through the one helper per platform`() {
        val kt = appDir.listFiles { f -> f.extension == "kt" }!!
        for (f in kt) {
            if (f.name == "FeedbackFx.kt") continue
            val src = f.readText()
            assertFalse(src.contains("LocalHapticFeedback"), "${f.name}: use rememberFeedback().haptic(), not LocalHapticFeedback")
            assertFalse(src.contains("performHapticFeedback"), "${f.name}: use rememberFeedback().haptic()")
        }
        for (f in webApp.listFiles { x -> x.extension == "ts" }!!) {
            if (f.name == "fx.ts") continue
            assertFalse(f.readText().contains("navigator.vibrate"), "${f.name}: use fx.ts haptic()")
        }
    }

    /** Never on the audio beat: no haptic from state / sequencer / audio code — only from
     *  UI input handlers. */
    @Test fun `no haptic is fired from state, sequencer or audio code`() {
        val stateKt = appDir.listFiles { f -> f.extension == "kt" && (f.name.endsWith("State.kt") || f.name == "Transport.kt") }!!
        val audioKt = audioDir.walkTopDown().filter { it.extension == "kt" }.toList()
        for (f in stateKt.toList() + audioKt) {
            assertFalse(Regex("""\bhaptic\(""").containsMatchIn(f.readText()), "${f.name}: haptics only from UI input handlers")
        }
        val stateTs = webApp.listFiles { f -> f.extension == "ts" && (f.name.endsWith("State.ts") || f.name == "transport.ts" || f.name == "sequencerDriver.ts") }!!
        val audioTs = webAudio.walkTopDown().filter { it.extension == "ts" }.toList()
        for (f in stateTs.toList() + audioTs) {
            assertFalse(Regex("""\bhaptic\(""").containsMatchIn(f.readText()), "${f.name}: haptics only from UI input handlers")
        }
    }

    @Test fun `both settings are persisted and exported on both platforms`() {
        val repo = File(appDir, "SettingsRepository.kt").readText()
        val web = File(webApp, "appState.ts").readText()
        for (k in listOf("haptics", "reduceMotion")) {
            assertTrue(repo.contains("settings[\"$k\"]"), "Android export lacks $k")
            assertTrue(repo.contains("bool(\"$k\")"), "Android import lacks $k")
            assertTrue(web.contains("$k: this.$k"), "web export / blob lacks $k")
        }
    }
}
