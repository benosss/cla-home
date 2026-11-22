package app.clahome.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import app.clahome.ui.motion.FRAME_NANOS

/**
 * Animates to [target] on [spec] from [velocity] so that every frame shows movement, from the first one on.
 *
 * A plain `animateTo` plays its start value on its first frame: a frame of standstill at the start of every glide,
 * and at every retarget (the moving pill or ring stops dead for a frame, then goes on). Here the animation runs one
 * panel frame ahead of its own clock instead. And when nothing was running ([interrupted] false, a fresh start) the
 * value takes the spring's first step at once, so the frame being drawn already shows it, as the press feedback does
 * (motion's `animateToLeading`). When a running animation was interrupted, it has already moved this frame, so the
 * new one only continues from the next frame on: no double step.
 *
 * For a retarget that re-anchors its value first (the rail pill, the knob ring: `snapTo` the distance left, which
 * forgets the speed), pass the velocity and `isRunning` read before the snap. Springs are memoryless, so running
 * ahead from the current value and velocity is the same curve a frame earlier.
 */
internal suspend fun Animatable<Float, AnimationVector1D>.glideTo(target: Float, spec: FiniteAnimationSpec<Float>, velocity: Float, interrupted: Boolean) {
    var v = velocity
    if (!interrupted) {
        val curve = TargetBasedAnimation(spec, Float.VectorConverter, value, target, velocity)
        if (curve.durationNanos <= FRAME_NANOS) {
            snapTo(target)
            return
        }
        v = curve.getVelocityVectorFromNanos(FRAME_NANOS).value
        snapTo(curve.getValueFromNanos(FRAME_NANOS))
    }
    animateTo(target, LeadingSpec(spec, FRAME_NANOS), initialVelocity = v)
}

/** [inner], played [leadNanos] ahead: its first frame already shows that much of the movement. */
private class LeadingSpec(private val inner: FiniteAnimationSpec<Float>, private val leadNanos: Long) : FiniteAnimationSpec<Float> {
    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<Float, V>): VectorizedFiniteAnimationSpec<V> =
        Leading(inner.vectorize(converter), leadNanos)
}

private class Leading<V : AnimationVector>(private val inner: VectorizedFiniteAnimationSpec<V>, private val leadNanos: Long) : VectorizedFiniteAnimationSpec<V> {
    override fun getValueFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
        inner.getValueFromNanos(playTimeNanos + leadNanos, initialValue, targetValue, initialVelocity)

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
        inner.getVelocityFromNanos(playTimeNanos + leadNanos, initialValue, targetValue, initialVelocity)

    override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long =
        (inner.getDurationNanos(initialValue, targetValue, initialVelocity) - leadNanos).coerceAtLeast(0L)
}
