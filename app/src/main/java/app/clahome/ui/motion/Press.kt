package app.clahome.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch

/**
 * Press feedback (docs/MOTION.md "Any press", REQUIREMENTS L2), built into `Modifier.tap`: everything after this
 * modifier in the chain scales down on finger-down (press token) and springs back on release or cancel (release
 * token). 0.96 when the element's larger side is at most 200 px, else 0.98, read from the layer's own size.
 *
 * It only watches [source]'s [PressInteraction]s, so it works the same with long press, and the knob (which
 * activates without pressing) is unaffected. Reduce motion dims instead of scaling; tests snap.
 * The spring starts one frame ahead ([glideTo]), so the first frame after finger-down already shows it, and a release
 * that interrupts the press carries on with the speed it had.
 * The value is read only in the layer block: pressing never recomposes anything.
 */
@Composable
fun Modifier.pressFeedback(source: InteractionSource): Modifier {
    val motion = LocalMotion.current
    val policy by rememberUpdatedState(motion)
    val progress = remember { Animatable(0f, PRESS_PROGRESS_THRESHOLD) }
    LaunchedEffect(source) {
        val pressed = mutableListOf<PressInteraction.Press>()
        // Each change starts its spring in a child after reading the running one's speed and state: a cancelled
        // Animatable forgets them, so a release right after a quick press would restart from a standstill.
        source.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> pressed += i
                is PressInteraction.Release -> pressed -= i.press
                is PressInteraction.Cancel -> pressed -= i.press
                else -> return@collect
            }
            val target = if (pressed.isEmpty()) 0f else 1f
            val velocity = progress.velocity
            val running = progress.isRunning
            launch { progress.pressTo(target, policy, velocity, running) }
        }
    }
    val reduced = motion.mode == MotionMode.REDUCED
    val layer: GraphicsLayerScope.() -> Unit = remember(progress, reduced) {
        {
            val p = progress.value
            if (reduced) {
                alpha = 1f - PRESS_DIM * p.coerceIn(0f, 1f)
            } else {
                val s = 1f - (1f - Distances.pressScale(size.width, size.height)) * p
                scaleX = s
                scaleY = s
            }
        }
    }
    val probe: () -> Float = remember(progress) { { progress.value } }
    return this
        .semantics { this[PressProgress] = probe }
        .graphicsLayer(layer)
}

/**
 * Down: the press token. Up: the release token (it overshoots a little parked, like iOS). From [velocity], one frame
 * ahead ([glideTo]; [interrupted]: a spring was running when this change came).
 */
private suspend fun Animatable<Float, AnimationVector1D>.pressTo(target: Float, motion: MotionPolicy, velocity: Float, interrupted: Boolean) {
    when (motion.mode) {
        MotionMode.NONE, MotionMode.REDUCED -> snapTo(target)
        else -> glideTo(target, motion.move(if (target > 0f) Springs.Press else Springs.Release, PRESS_PROGRESS_THRESHOLD), velocity, interrupted)
    }
}

/** Reduce motion: a pressed control dims to 80 % instead of scaling. */
private const val PRESS_DIM = 0.2f

/** Progress 0..1 maps onto at most 0.04 of scale: 0.01 of progress is well under [Thresholds.SCALE] x 20. */
private const val PRESS_PROGRESS_THRESHOLD = 0.01f

/**
 * Test hook: how far the element is pressed (0 = rest, 1 = fully pressed; slightly below 0 while the release
 * overshoots). Read by the press tests and the recorder; never by the UI.
 */
val PressProgress = SemanticsPropertyKey<() -> Float>("PressProgress")
