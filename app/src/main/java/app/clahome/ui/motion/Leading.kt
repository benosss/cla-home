package app.clahome.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec

/*
 * Starting one panel frame ahead (docs/MOTION.md "Immediate response", REQUIREMENTS L2).
 *
 * Compose shows an animation's start value on its first frame: an Animatable's animateTo plays time 0 on the frame
 * after the call, and a Transition (AnimatedContent, AnimatedVisibility, animateFloat) starts its clock only on the
 * frame after the one that composed the change. Either way the frame drawn right after a trigger, or a retarget,
 * shows no movement: a press that reads a frame late, an alert that is still at alpha 0 two frames in, a gliding pill
 * that stops dead for one frame at every retarget.
 *
 * A spring is memoryless, so playing it one frame ahead of its own clock, from the current value and velocity, is the
 * same curve a frame earlier. [leading] does that for any spec (transitions use it); [glideTo] and
 * [animateToLeading] do it for an Animatable.
 */

/**
 * [spec], played one panel frame ([FRAME_NANOS]) ahead: the first frame it draws already shows its first step. For
 * transition specs (a Transition only starts on the frame after the change, so the lead is never a double step,
 * also on a retarget halfway). Snaps stay snaps, and leading a spec twice leads it once.
 */
fun <T> leading(spec: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> = when (spec) {
    is LeadingSpec<T>, is SnapSpec<T> -> spec
    else -> LeadingSpec(spec)
}

/** The spec under a [leading] wrapper (itself when it has none). */
internal fun <T> FiniteAnimationSpec<T>.unleading(): FiniteAnimationSpec<T> = if (this is LeadingSpec<T>) inner else this

private data class LeadingSpec<T>(val inner: FiniteAnimationSpec<T>) : FiniteAnimationSpec<T> {
    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<T, V>): VectorizedFiniteAnimationSpec<V> =
        LeadingVectorized(inner.vectorize(converter))
}

private class LeadingVectorized<V : AnimationVector>(private val inner: VectorizedFiniteAnimationSpec<V>) : VectorizedFiniteAnimationSpec<V> {
    override fun getValueFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
        inner.getValueFromNanos(playTimeNanos + FRAME_NANOS, initialValue, targetValue, initialVelocity)

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
        inner.getVelocityFromNanos(playTimeNanos + FRAME_NANOS, initialValue, targetValue, initialVelocity)

    override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long =
        (inner.getDurationNanos(initialValue, targetValue, initialVelocity) - FRAME_NANOS).coerceAtLeast(0L)
}

/**
 * Animates to [target] on [spec] from [velocity] so that every frame shows movement, from the first one on.
 *
 * The animation runs one panel frame ahead of its own clock. On a fresh start ([interrupted] false) the value also
 * takes the spring's first step at once, so the frame being drawn already shows it. When a running animation was
 * interrupted, it has already moved this frame, so the new one only continues from the next frame on: no double step
 * and no standstill.
 *
 * For a retarget that re-anchors the value first (the rail pill, the knob ring: `snapTo` the distance left, which
 * forgets the speed), pass the velocity and `isRunning` read before the snap.
 */
suspend fun Animatable<Float, AnimationVector1D>.glideTo(target: Float, spec: FiniteAnimationSpec<Float>, velocity: Float, interrupted: Boolean) {
    val base = spec.unleading()
    if (base is SnapSpec<Float>) {
        snapTo(target)
        return
    }
    var v = velocity
    if (!interrupted) {
        val curve = TargetBasedAnimation(base, Float.VectorConverter, value, target, velocity)
        if (curve.durationNanos <= FRAME_NANOS) {
            snapTo(target)
            return
        }
        v = curve.getVelocityVectorFromNanos(FRAME_NANOS).value
        snapTo(curve.getValueFromNanos(FRAME_NANOS))
    }
    animateTo(target, leading(base), initialVelocity = v)
}

/**
 * Animates to [target] with [spec], started one frame ahead ([glideTo] from the Animatable's own value, velocity and
 * running state): the frame drawn right after the trigger already shows the spring's first step, so a press reads
 * within one frame (L2), and a retarget halfway carries on without a frame of standstill.
 */
suspend fun Animatable<Float, AnimationVector1D>.animateToLeading(target: Float, spec: FiniteAnimationSpec<Float>) =
    glideTo(target, spec, velocity, interrupted = isRunning)
