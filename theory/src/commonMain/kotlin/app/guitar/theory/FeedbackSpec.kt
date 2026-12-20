package app.guitar.theory

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * The feedback vocabulary (GUI_DESIGN.md §5, GUI review §4.3 / §4.5), as pure data and
 * logic so both platforms share one spec and it is unit-testable without a UI.
 * Web twin: chorect-web/src/theory/feedbackSpec.ts.
 *
 * Haptics are fired ONLY from user-input handlers (a tap, a long-press, an answer, a
 * tuner reading crossing into tune) — never from a sequencer / beat callback, because
 * the vibration motor is audible and would fight the click while a loop plays.
 */
enum class HapticKind {
    /** Light tick: step cell placed / cleared, chip toggled, segmented change. */
    Tick,
    /** Correct answer; tuner entering ±5 cents. */
    Confirm,
    /** Wrong answer; destructive action committed. */
    Reject,
    /** A long-press was recognised (audition, context menu). */
    LongPress,
}

/** Motion constants and the shared easing maths. Everything is skipped when reduced. */
object MotionSpec {
    const val ANSWER_PULSE_MS = 180
    const val ANSWER_PULSE_SCALE = 1.04f
    const val ANSWER_SHAKE_MS = 240
    const val ANSWER_SHAKE_CYCLES = 3
    const val ANSWER_SHAKE_DP = 4f
    const val CELL_POP_MS = 90
    const val CELL_POP_FROM = 0.85f
    const val PROGRESS_TWEEN_MS = 300
    const val SELECTION_TWEEN_MS = 100
    const val REVEAL_FADE_MS = 160

    /** Motion is off when the app's "Reduce motion" switch is on, or the OS animator
     *  duration scale is 0 (Android "Remove animations"; web: prefers-reduced-motion). */
    fun reduced(setting: Boolean, osAnimatorScale: Float): Boolean = setting || osAnimatorScale == 0f

    /** Horizontal shake offset (dp) at progress [t] in 0..1: [ANSWER_SHAKE_CYCLES] sine
     *  cycles of [ANSWER_SHAKE_DP] amplitude, decaying linearly to rest at t = 1. */
    fun shakeOffset(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return (sin(2.0 * PI * ANSWER_SHAKE_CYCLES * c) * ANSWER_SHAKE_DP * (1f - c)).toFloat()
    }

    /** Correct-answer pulse scale at progress [t]: 1 → [ANSWER_PULSE_SCALE] at t = 0.5 → 1. */
    fun pulseScale(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return 1f + (ANSWER_PULSE_SCALE - 1f) * sin(PI * c).toFloat()
    }
}

/**
 * "Tuner enters ±5 cents → CONFIRM, once per entry." Feed every reading to [update]; it
 * returns true exactly on the reading that ENTERS the window. Hysteresis: the reading must
 * leave by more than exitCents (or go silent) before another entry can fire, so pitch
 * jitter on the ±5 boundary does not buzz the phone.
 */
class InTuneEdge(private val enterCents: Float = 5f, private val exitCents: Float = 8f) {
    var inside = false
        private set

    fun update(cents: Float?): Boolean {
        if (cents == null || abs(cents) > exitCents) { inside = false; return false }
        if (!inside && abs(cents) <= enterCents) { inside = true; return true }
        return false
    }
}

/**
 * Answer-verdict haptics for a trainer that reveals one or more verdicts (a progression's
 * bars, a single interval answer). Feed the current verdict list to [update]; when verdicts
 * newly appear it returns [HapticKind.Confirm] if every new one is correct, else
 * [HapticKind.Reject]; null when nothing new was judged (including a reset to unjudged).
 */
class VerdictEdge {
    private var last: List<Boolean?> = emptyList()

    fun update(verdicts: List<Boolean?>): HapticKind? {
        var anyNew = false
        var anyWrong = false
        for ((i, v) in verdicts.withIndex()) {
            if (v != null && last.getOrNull(i) == null) {
                anyNew = true
                if (!v) anyWrong = true
            }
        }
        last = verdicts.toList()
        return when {
            !anyNew -> null
            anyWrong -> HapticKind.Reject
            else -> HapticKind.Confirm
        }
    }
}
