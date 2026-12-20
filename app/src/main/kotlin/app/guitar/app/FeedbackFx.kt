package app.guitar.app

import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import app.guitar.theory.HapticKind
import app.guitar.theory.MotionSpec
import app.guitar.theory.VerdictEdge
import kotlin.math.hypot

/*
 * THE haptics + motion helper (GUI_DESIGN.md §5). Web twin: chorect-web/src/app/fx.ts; the
 * shared spec (durations, shake / pulse curves, tuner + verdict edges) is
 * theory/.../FeedbackSpec.kt. Every haptic in the app goes through [Feedback.haptic]
 * (pinned by FeedbackSpecTest), and only from a UI input handler — never from a sequencer
 * / beat callback, so the motor never buzzes on the beat of a playing loop.
 */

/** Haptics + motion switches for the composition below [ProvideFeedback]. */
@Stable
class Feedback internal constructor(
    private val view: View?,
    val hapticsOn: Boolean,
    /** Settings "Reduce motion" OR the OS "Remove animations" (animator scale 0). */
    val reduceMotion: Boolean,
) {
    fun haptic(kind: HapticKind) {
        if (!hapticsOn) return
        view?.performHapticFeedback(hapticConstant(kind))
    }

    /** A [ms] tween, or an instant snap when motion is reduced. */
    fun <T> spec(ms: Int): FiniteAnimationSpec<T> = if (reduceMotion) snap() else tween(ms)
}

/** Android constant for a [HapticKind], with fallbacks below API 30 (CONFIRM / REJECT). */
private fun hapticConstant(kind: HapticKind): Int = when (kind) {
    HapticKind.Tick -> HapticFeedbackConstants.CLOCK_TICK
    HapticKind.LongPress -> HapticFeedbackConstants.LONG_PRESS
    HapticKind.Confirm ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
        else HapticFeedbackConstants.VIRTUAL_KEY
    HapticKind.Reject ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT
        else HapticFeedbackConstants.LONG_PRESS
}

val LocalFeedback = compositionLocalOf { Feedback(view = null, hapticsOn = false, reduceMotion = true) }

@Composable
fun rememberFeedback(): Feedback = LocalFeedback.current

/** Provide [LocalFeedback] from the persisted switches and the OS animator scale. */
@Composable
fun ProvideFeedback(state: AppState, content: @Composable () -> Unit) {
    val view = LocalView.current
    val resolver = LocalContext.current.contentResolver
    val osScale = remember(resolver) {
        runCatching { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)
    }
    val fx = remember(view, state.hapticsEnabled, state.reduceMotion, osScale) {
        Feedback(view, state.hapticsEnabled, MotionSpec.reduced(state.reduceMotion, osScale))
    }
    CompositionLocalProvider(LocalFeedback provides fx, content = content)
}

/** Confirm / Reject when answer verdicts newly appear (not when a screen opens on
 *  already-judged answers). [key] re-primes the edge, e.g. a different question shown. */
@Composable
fun VerdictHaptics(key: Any?, verdicts: List<Boolean?>) {
    val fx = LocalFeedback.current
    val edge = remember(key) { VerdictEdge().also { it.update(verdicts) } }
    SideEffect { edge.update(verdicts)?.let { fx.haptic(it) } }
}

/** A value's previous composition, for the "changed from → to" motion triggers. */
@Composable
private fun <T> rememberPrevious(value: T): T {
    val box = remember { arrayOf<Any?>(value) }
    @Suppress("UNCHECKED_CAST") val prev = box[0] as T
    SideEffect { box[0] = value }
    return prev
}

/** Answer motion: when [verdict] turns true, a 1.04 scale pulse (180 ms); when it turns
 *  false, a 3-cycle 4 dp horizontal shake (240 ms). Nothing when motion is reduced or the
 *  screen opens on an already-judged answer. */
@Composable
fun Modifier.answerFx(verdict: Boolean?): Modifier {
    val fx = LocalFeedback.current
    val progress = remember { Animatable(1f) }
    var kind by remember { mutableStateOf<Boolean?>(null) }
    val prev = rememberPrevious(verdict)
    LaunchedEffect(verdict) {
        if (verdict == null || prev != null || fx.reduceMotion) { progress.snapTo(1f); return@LaunchedEffect }
        kind = verdict
        progress.snapTo(0f)
        progress.animateTo(1f, tween(if (verdict) MotionSpec.ANSWER_PULSE_MS else MotionSpec.ANSWER_SHAKE_MS, easing = LinearEasing))
    }
    return this.graphicsLayer {
        val t = progress.value
        when (kind) {
            true -> { val s = MotionSpec.pulseScale(t); scaleX = s; scaleY = s }
            false -> translationX = MotionSpec.shakeOffset(t) * density
            null -> Unit
        }
    }
}

/** A correct answer's square fills [color] from its centre (grows over 180 ms, then stays).
 *  Place it AFTER the square's own background so the fill draws on top of it. */
@Composable
fun Modifier.answerFill(verdict: Boolean?, color: Color): Modifier {
    val fx = LocalFeedback.current
    val prev = rememberPrevious(verdict)
    val grow = remember { Animatable(if (verdict == true) 1f else 0f) }
    LaunchedEffect(verdict) {
        when {
            verdict != true -> grow.snapTo(0f)
            prev == null && !fx.reduceMotion -> { grow.snapTo(0f); grow.animateTo(1f, tween(MotionSpec.ANSWER_PULSE_MS)) }
            else -> grow.snapTo(1f)
        }
    }
    return this.drawBehind {
        val f = grow.value
        if (f > 0f) drawCircle(color, radius = hypot(size.width, size.height) / 2f * f, center = Offset(size.width / 2f, size.height / 2f))
    }
}

/** Drum cell place: 0.85 → 1.0 scale pop (90 ms) each time [trigger] changes (a user tap)
 *  and the cell is [filled] — never on a pattern load or a playhead pass. */
@Composable
fun Modifier.cellPop(trigger: Int, filled: Boolean): Modifier {
    val fx = LocalFeedback.current
    val scale = remember { Animatable(1f) }
    LaunchedEffect(trigger) {
        if (trigger > 0 && filled && !fx.reduceMotion) {
            scale.snapTo(MotionSpec.CELL_POP_FROM)
            scale.animateTo(1f, tween(MotionSpec.CELL_POP_MS))
        } else scale.snapTo(1f)
    }
    return this.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

/** Progress bar / score ring value tween (300 ms). */
@Composable
fun animatedProgress(target: Float): State<Float> =
    animateFloatAsState(target, LocalFeedback.current.spec(MotionSpec.PROGRESS_TWEEN_MS), label = "progress")

/** Chip / segmented selection background tween (100 ms). Never for the playhead column,
 *  which must stay sample-honest (no tween). */
@Composable
fun selectionColor(target: Color): State<Color> =
    animateColorAsState(target, LocalFeedback.current.spec(MotionSpec.SELECTION_TWEEN_MS), label = "selection")

/** Reveal card fade-through (160 ms) between [target] states. */
@Composable
fun <T> FadeThrough(target: T, content: @Composable (T) -> Unit) {
    Crossfade(targetState = target, animationSpec = LocalFeedback.current.spec<Float>(MotionSpec.REVEAL_FADE_MS),
        label = "reveal", content = content)
}
