package app.clahome.ui.motion

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer

/*
 * Draw-phase helpers (docs/MOTION.md "Implementation rules"): an animated value is read only inside a layer block,
 * so a running animation updates layer properties and never recomposes or relayouts. Pass lambdas, not values:
 *     val y = motionOffset(if (shown) 0f else -40f, Springs.Snappy, "banner-y")
 *     val a = motionAlpha(if (shown) 1f else 0f, Springs.Smooth, "banner-a")
 *     Box(Modifier.motionLayer(alpha = { a.value }, translationY = { y.value }))
 */

/** A translation in px that springs to [target] on [token] under the current policy. Read `.value` in a lambda. */
@Composable
fun motionOffset(target: Float, token: SpringToken, label: String): State<Float> =
    animateFloatAsState(target, LocalMotion.current.offset(token), label = label)

/** A scale that springs to [target] on [token]. Reduce motion and tests snap it. */
@Composable
fun motionScale(target: Float, token: SpringToken, label: String): State<Float> =
    animateFloatAsState(target, LocalMotion.current.scale(token), label = label)

/** An alpha (or 0..1 progress) that springs to [target] on [token]; reduce motion makes it a short crossfade. */
@Composable
fun motionAlpha(target: Float, token: SpringToken, label: String): State<Float> =
    animateFloatAsState(target, LocalMotion.current.fade(token), label = label)

/**
 * A graphics layer whose alpha, scale and translation are read in the draw phase. Defaults leave the element as it
 * is. Never put this on the Waze panel or anything that contains it (MotionRulesTest).
 *
 * An element that both fades and moves (or scales) gets its fade in a layer of its own inside the moving one. A
 * software canvas (the recordings, drawn from the paused test clock) fades a layer through a buffer the size of the
 * layer's untransformed bounds, which would cut off an element that is moving and fading at once; nested, the buffer
 * moves with the element. The car's hardware renderer draws the same pixels either way, and an element that only
 * fades or only moves keeps a single layer.
 *
 * [modulateAlpha]: apply the alpha to each drawing operation instead of to the layer as a whole
 * ([CompositingStrategy.ModulateAlpha]), so a fade costs no offscreen buffer. The same pixels for an element whose
 * drawings don't overlap (one text, one rect); for a big container (the resume settle over the pages) overlapping
 * translucent drawings blend a little differently mid-fade, which is not visible at its 0.6 to 1, and spares the weak
 * GPU a full-screen buffer for 600 ms on every return to Home.
 */
fun Modifier.motionLayer(
    alpha: () -> Float = ONE,
    scale: () -> Float = ONE,
    translationX: () -> Float = ZERO,
    translationY: () -> Float = ZERO,
    origin: TransformOrigin = TransformOrigin.Center,
    modulateAlpha: Boolean = false,
): Modifier {
    val transforms = scale !== ONE || translationX !== ZERO || translationY !== ZERO
    val fades = alpha !== ONE
    val moved = if (!transforms) this else graphicsLayer {
        val s = scale()
        scaleX = s
        scaleY = s
        this.translationX = translationX()
        this.translationY = translationY()
        transformOrigin = origin
    }
    if (!fades) return moved
    return if (modulateAlpha) {
        moved.graphicsLayer {
            this.alpha = alpha()
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }
    } else {
        moved.graphicsLayer { this.alpha = alpha() }
    }
}

private val ONE: () -> Float = { 1f }
private val ZERO: () -> Float = { 0f }
