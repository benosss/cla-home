package app.clahome.ui.overlay

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.animation.core.animateFloat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import app.clahome.core.CallState
import app.clahome.core.OverlayEvent
import app.clahome.ui.motion.Distances
import app.clahome.ui.motion.FRAME_NANOS
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionMode
import app.clahome.ui.motion.MotionPolicy
import app.clahome.ui.motion.SpringToken
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.motionLayer
import app.clahome.ui.theme.Tokens

/*
 * How overlays arrive and leave (docs/MOTION.md "Catalogue": call arrives, call ends, banners, volume, climate,
 * overlay replaced). Each overlay element animates itself through its AnimatedContent / AnimatedVisibility scope's
 * transition, so a backdrop can fade while the card above it scales, and every value is read in the draw phase
 * (motionLayer). Specs come from the motion policy: snappy or smooth in, exit out, critically damped while moving,
 * alpha-only with reduce motion, snapped in tests. Every animation is a transition animation, so a reversal halfway
 * (a call card that is declined while it is still arriving, a volume pill that comes back while it is leaving)
 * continues from where it is, with its velocity.
 */

/** Where an overlay element lives on screen: it comes from there and goes back there. */
internal enum class OverlayPlace {
    /** The alert pill at the top (safety, warning, climate, "Route from iPhone"). */
    PILL,

    /** The active-call banner across the top of the map-free part of Home. */
    CALL_BANNER,

    /** The call card, centred in the map-free part of Home. */
    CALL_CARD,

    /** The call card's dim. A backdrop: it fades, and never moves or scales. */
    BACKDROP,

    /** The volume pill over the rail at the right edge. */
    VOLUME,
    ;

    /** The pill and the call banner share the top of the screen. */
    val atTop: Boolean get() = this == PILL || this == CALL_BANNER

    /** How far the element travels to be fully off its edge (top or right), in px. 0 = it doesn't travel. */
    val offscreenPx: Int get() = when (this) {
        PILL -> OverlayGeometry.BANNER_TOP + OverlayGeometry.BANNER_H // 96
        CALL_BANNER -> OverlayGeometry.CALL_BANNER_TOP + OverlayGeometry.CALL_BANNER_H // 136
        VOLUME -> Tokens.SCREEN_W - OverlayGeometry.VOLUME_X // 132
        CALL_CARD, BACKDROP -> 0
    }

    companion object {
        /** Where [e]'s main element lives (the call card's dim is extra). */
        fun of(e: OverlayEvent?): OverlayPlace? = when (e) {
            is OverlayEvent.Call -> if (e.call is CallState.Active) CALL_BANNER else CALL_CARD
            is OverlayEvent.SafetyAlert, is OverlayEvent.Warning, is OverlayEvent.ClimateFeedback -> PILL
            is OverlayEvent.VolumeFeedback -> VOLUME
            null -> null
        }
    }
}

/**
 * One element's arrival (from [fromX], [fromY], [fromScale] on [arriveToken]) and departure (to [toX], [toY],
 * [toScale] on the exit token). Alpha always goes 0 to 1 with the alert timing (legible within 150 ms) and back to 0
 * on the exit token.
 */
@Immutable
internal data class OverlayMove(
    val fromX: Float = 0f,
    val fromY: Float = 0f,
    val fromScale: Float = 1f,
    val arriveToken: SpringToken = Springs.Snappy,
    val toX: Float = 0f,
    val toY: Float = 0f,
    val toScale: Float = 1f,
)

internal object OverlayMoves {

    /**
     * How the element at [place] arrives and leaves under [motion] (pure; docs/MOTION.md):
     * - arriving over nothing: banners drop from off the top edge on snappy (40 px with a fade while moving), the
     *   volume pill slides in from off the right edge on snappy, the call card fades in from 1.06 (1.03 moving) on
     *   smooth;
     * - arriving in place of [replaced] (another overlay that leaves at the same time): on smooth; a banner taking
     *   over the top slot from another banner drops only 40 px, so the two never cross;
     * - leaving: on exit, banners slide back up, the volume pill slides out right, the call card fades out at 0.96;
     *   a banner that hands the top slot to [replacedBy] fades out at 0.96 in place instead of rising through it.
     * Reduce motion: alpha only. Tests: everything snaps (the specs do that).
     * [alert] (safety and warnings): they never overshoot, parked too, so their snappy drop is critically damped.
     */
    fun of(place: OverlayPlace, motion: MotionPolicy, replaced: OverlayPlace? = null, replacedBy: OverlayPlace? = null, alert: Boolean = false): OverlayMove {
        val travels = motion.mode == MotionMode.FULL || motion.mode == MotionMode.MOVING
        val exitScale = if (travels) Distances.EXIT_SCALE else 1f
        val token = when {
            replaced != null || place == OverlayPlace.CALL_CARD -> Springs.Smooth
            alert -> AlertDrop
            else -> Springs.Snappy
        }
        return when (place) {
            OverlayPlace.PILL, OverlayPlace.CALL_BANNER -> {
                val inFrom = if (replaced?.atTop == true) Distances.BANNER_MOVING_PX else place.offscreenPx
                val handsOver = replacedBy?.atTop == true
                OverlayMove(
                    fromY = -motion.bannerTravelPx(inFrom).toFloat(),
                    arriveToken = token,
                    toY = if (handsOver) 0f else -motion.bannerTravelPx(place.offscreenPx).toFloat(),
                    toScale = if (handsOver) exitScale else 1f,
                )
            }
            OverlayPlace.VOLUME -> {
                val travel = motion.edgeTravelPx(place.offscreenPx).toFloat()
                OverlayMove(fromX = travel, arriveToken = token, toX = travel)
            }
            OverlayPlace.CALL_CARD -> OverlayMove(fromScale = motion.callArrivalScale, arriveToken = token, toScale = exitScale)
            OverlayPlace.BACKDROP -> OverlayMove(arriveToken = token)
        }
    }
}

/**
 * Snappy as safety alerts and warnings drop in: its response, never overshooting (docs/MOTION.md "Driving rules": no
 * overshoot ever for them), which is snappy as it applies while moving.
 */
internal val AlertDrop: SpringToken = Springs.Snappy.copy(name = "snappy-alert", dampingRatio = Springs.Snappy.movingDampingRatio)

/** An overlay element's animated layer values. Read them only in the draw phase (see [overlayLayer]). */
@Stable
internal class OverlayLayerValues(
    private val alphaState: State<Float>,
    private val scaleState: State<Float>,
    private val xState: State<Float>,
    private val yState: State<Float>,
) {
    val alpha: Float get() = alphaState.value
    val scale: Float get() = scaleState.value
    val translationX: Float get() = xState.value
    val translationY: Float get() = yState.value
}

/**
 * The layer values of an element that arrives and leaves with [transition] (an AnimatedContent or AnimatedVisibility
 * scope's transition) as [move] describes. [move] is read on every recomposition, so the departure can depend on
 * what replaces the element.
 */
@Composable
internal fun overlayLayerValues(transition: Transition<EnterExitState>, move: OverlayMove, label: String): OverlayLayerValues {
    val motion = LocalMotion.current
    val alpha = transition.animateFloat(
        transitionSpec = { motion.overlayFade(targetState == EnterExitState.Visible) },
        label = "$label-alpha",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    val scale = transition.animateFloat(
        transitionSpec = { leading(motion.scale(if (targetState == EnterExitState.Visible) move.arriveToken else Springs.Exit)) },
        label = "$label-scale",
    ) { state -> state.pick(move.fromScale, 1f, move.toScale) }
    val x = transition.animateFloat(
        transitionSpec = { leading(motion.offset(if (targetState == EnterExitState.Visible) move.arriveToken else Springs.Exit)) },
        label = "$label-x",
    ) { state -> state.pick(move.fromX, 0f, move.toX) }
    val y = transition.animateFloat(
        transitionSpec = { leading(motion.offset(if (targetState == EnterExitState.Visible) move.arriveToken else Springs.Exit)) },
        label = "$label-y",
    ) { state -> state.pick(move.fromY, 0f, move.toY) }
    return OverlayLayerValues(alpha, scale, x, y)
}

/**
 * An overlay element's alpha: in with the alert timing (legible within 150 ms, never overshooting), out on the exit
 * token. Both start one frame ahead ([leading]).
 */
internal fun MotionPolicy.overlayFade(arriving: Boolean): FiniteAnimationSpec<Float> =
    leading(if (arriving) alertFade() else fade(Springs.Exit))

/**
 * [spec], started one panel frame ahead (like the foundation's animateToLeading, for transition animations): the
 * first frame an animation draws already shows its first step instead of its start value. A Compose transition only
 * starts its clock on the frame after the one that composed the element, so without this an alert would sit at
 * alpha 0 for two frames and reach 0.9 too late for the 150 ms rule. A spring is memoryless, so starting from its
 * own one-frame-later value and velocity is the same curve a frame earlier; a retarget halfway does the same from
 * wherever the element is, so it never jumps. Snaps (tests, reduce motion's movement) stay snaps.
 */
internal fun <T> leading(spec: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> = LeadingSpec(spec)

private data class LeadingSpec<T>(val spec: FiniteAnimationSpec<T>) : FiniteAnimationSpec<T> {
    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<T, V>): VectorizedFiniteAnimationSpec<V> =
        LeadingVectorizedSpec(spec.vectorize(converter))
}

private class LeadingVectorizedSpec<V : AnimationVector>(private val spec: VectorizedFiniteAnimationSpec<V>) : VectorizedFiniteAnimationSpec<V> {
    override fun getValueFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
        spec.getValueFromNanos(playTimeNanos + FRAME_NANOS, initialValue, targetValue, initialVelocity)

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
        spec.getVelocityFromNanos(playTimeNanos + FRAME_NANOS, initialValue, targetValue, initialVelocity)

    override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long =
        (spec.getDurationNanos(initialValue, targetValue, initialVelocity) - FRAME_NANOS).coerceAtLeast(0L)
}

private fun EnterExitState.pick(pre: Float, visible: Float, post: Float): Float = when (this) {
    EnterExitState.PreEnter -> pre
    EnterExitState.Visible -> visible
    EnterExitState.PostExit -> post
}

/** One frame of an overlay element, for tests: what its layer draws with. */
@Immutable
internal data class OverlayFrame(val alpha: Float, val scale: Float, val translationX: Float, val translationY: Float)

/** Test hook: an overlay element's layer values at the current frame (docs/MOTION.md "Verification"). */
internal val OverlayFrameKey = SemanticsPropertyKey<() -> OverlayFrame>("OverlayFrame")

/** Test tag of an overlay element: "overlay:<name>". */
internal fun overlayTag(name: String) = "overlay:$name"

/**
 * Draws this element with [values] (and [extraAlpha], a second fade such as the call card's crossfade into the
 * banner), all read in the draw phase. Tagged [name] for the motion tests. Put it right after the element's position
 * and before its size, so it scales about the element's own centre. Never on the Waze panel.
 *
 * The fade is a layer of its own inside the moving one. A software canvas (the recordings, drawn from the paused test
 * clock) fades a layer through a buffer the size of the layer's untransformed bounds, which would cut off an element
 * that is both moving and fading; nested, the buffer moves with the element. The car's hardware renderer draws the
 * same pixels either way.
 */
internal fun Modifier.overlayLayer(name: String, values: OverlayLayerValues, extraAlpha: State<Float>? = null): Modifier {
    val alpha: () -> Float = if (extraAlpha == null) ({ values.alpha }) else ({ values.alpha * extraAlpha.value })
    return this
        .semantics {
            this[OverlayFrameKey] = { OverlayFrame(alpha(), values.scale, values.translationX, values.translationY) }
        }
        .testTag(overlayTag(name))
        .motionLayer(scale = { values.scale }, translationX = { values.translationX }, translationY = { values.translationY })
        .motionLayer(alpha = alpha)
}

/**
 * For an AnimatedContent whose elements animate themselves through its scope's transition ([overlayLayerValues]):
 * the container adds no fade or slide of its own, and sizes nothing per frame. It still keeps a leaving element
 * composed until its own animations end. [targetZIndex] below 0 draws the arriving content under the leaving one.
 */
@Suppress("UnusedReceiverParameter") // Reads as part of the motion API at the call site.
internal fun MotionPolicy.byElement(targetZIndex: Float = 0f): ContentTransform =
    ContentTransform(EnterTransition.None, ExitTransition.None, targetContentZIndex = targetZIndex, sizeTransform = null)

/** [byElement] for an AnimatedVisibility: its content animates itself. */
@Suppress("UnusedReceiverParameter")
internal fun MotionPolicy.elementEnter(): EnterTransition = EnterTransition.None

/** [byElement] for an AnimatedVisibility: its content animates itself. */
@Suppress("UnusedReceiverParameter")
internal fun MotionPolicy.elementExit(): ExitTransition = ExitTransition.None
