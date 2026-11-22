package app.clahome.ui.motion

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.animation.fadeIn as fadeInOf
import androidx.compose.animation.fadeOut as fadeOutOf

/*
 * A swap in place: one content replaced by another in the same spot (the Phone page's Answer becoming Hang up, the
 * setup code's buttons giving way to the QR). A plain fade through runs both fades at once, so where they overlap the
 * two double-expose for about 100 ms. A swap drives both sides from one progress instead: the old content is gone by
 * [SWAP_POINT] of it, and only then does the new one fade in, so they are never drawn on top of each other.
 */

/** Progress at which the old content has faded out and the new one starts to fade in. */
const val SWAP_POINT = 0.35f

/** The content being replaced, at swap [progress]: fully drawn at 0, gone by [SWAP_POINT]. */
fun swapOutAlpha(progress: Float): Float = (1f - progress / SWAP_POINT).coerceIn(0f, 1f)

/** The new content, at swap [progress]: invisible until [SWAP_POINT], fully drawn at 1. */
fun swapInAlpha(progress: Float): Float = ((progress - SWAP_POINT) / (1f - SWAP_POINT)).coerceIn(0f, 1f)

/**
 * A swap in place for AnimatedContent: the old content fades out over the first [SWAP_POINT] of [token]'s progress
 * (smooth by default), the new one fades in over the rest. Both sides run on the same spring and start together, so
 * they never overlap; both start one frame ahead ([leading]). No size animation. Reduce motion: the same swap on its
 * short crossfade; tests snap. A reversal halfway carries on from each side's current alpha, without a jump.
 */
fun MotionPolicy.swapInPlace(token: SpringToken = Springs.Smooth): ContentTransform =
    ContentTransform(fadeInOf(swapAlphaIn(token)), fadeOutOf(swapAlphaOut(token)), sizeTransform = null)

/**
 * The incoming side of a swap as an alpha spec (for a fade in that comes with a slide, like the track text): invisible
 * until [SWAP_POINT] of [token]'s progress, then fading in. Starts one frame ahead; tests snap.
 */
fun MotionPolicy.swapAlphaIn(token: SpringToken = Springs.Smooth): FiniteAnimationSpec<Float> = leading(swapped(fade(token), ::swapInAlpha))

/** The outgoing side of a swap as an alpha spec: gone by [SWAP_POINT] of [token]'s progress. Starts one frame ahead. */
fun MotionPolicy.swapAlphaOut(token: SpringToken = Springs.Smooth): FiniteAnimationSpec<Float> =
    leading(swapped(fade(token)) { p -> 1f - swapOutAlpha(p) })

/** [progress] (a 0..1 spec) mapped through [curve]: the value goes from its start to its target as curve(progress). */
private fun swapped(progress: FiniteAnimationSpec<Float>, curve: (Float) -> Float): FiniteAnimationSpec<Float> =
    if (progress is SnapSpec<Float>) progress else SwapSpec(progress, curve)

private class SwapSpec(private val progress: FiniteAnimationSpec<Float>, private val curve: (Float) -> Float) : FiniteAnimationSpec<Float> {
    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<Float, V>): VectorizedFiniteAnimationSpec<V> =
        SwapVectorized(progress.vectorize(converter), converter, curve)
}

private class SwapVectorized<V : AnimationVector>(
    private val progress: VectorizedFiniteAnimationSpec<V>,
    private val converter: TwoWayConverter<Float, V>,
    private val curve: (Float) -> Float,
) : VectorizedFiniteAnimationSpec<V> {
    private val zero = converter.convertToVector(0f)
    private val one = converter.convertToVector(1f)

    private fun p(playTimeNanos: Long): Float = converter.convertFromVector(progress.getValueFromNanos(playTimeNanos, zero, one, zero))

    override fun getValueFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V {
        val from = converter.convertFromVector(initialValue)
        val to = converter.convertFromVector(targetValue)
        return converter.convertToVector(from + (to - from) * curve(p(playTimeNanos)))
    }

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V {
        // One millisecond's change, per second: a fade's velocity only matters to a retarget, which restarts the swap.
        val a = converter.convertFromVector(getValueFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity))
        val b = converter.convertFromVector(getValueFromNanos(playTimeNanos + VELOCITY_STEP_NANOS, initialValue, targetValue, initialVelocity))
        return converter.convertToVector((b - a) * (1_000_000_000f / VELOCITY_STEP_NANOS))
    }

    override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long = progress.getDurationNanos(zero, one, zero)
}

private const val VELOCITY_STEP_NANOS = 1_000_000L
