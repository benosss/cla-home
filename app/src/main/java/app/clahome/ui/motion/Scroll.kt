package app.clahome.ui.motion

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.FloatDecayAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.generateDecayAnimationSpec
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sign

/*
 * iOS scroll physics (docs/MOTION.md "Lists and grids", REQUIREMENTS L5): 1:1 drag, iOS's normal deceleration on
 * release, and the rubber band at the edges, springing back with the release token.
 *
 * Compose 1.7.8 (BOM 2025.03.01) has no overscroll-effect parameter on LazyColumn, LazyVerticalGrid or
 * verticalScroll (that arrived in 1.8, which needs compileSdk 35). So the Android glow is turned off at the root
 * ([NoOverscrollGlow]) and the rubber band is a nested-scroll modifier that sits in front of the scrollable
 * ([rubberBand]). See docs/MOTION.md "Implementation notes".
 *
 * One line per scrollable:
 *     LazyVerticalGrid(..., modifier = Modifier.rubberBand(), flingBehavior = rememberIosFlingBehavior())
 *     LazyColumn(..., modifier = Modifier.rubberBand(), flingBehavior = rememberIosFlingBehavior())
 *     Column(Modifier.iosVerticalScroll(rememberScrollState())) { ... }
 */

/** The formulas, pure and unit-tested. */
object IosScroll {
    /** UIScrollView.DecelerationRate.normal: velocity x 0.998 every millisecond. */
    const val DECELERATION_RATE_PER_MS = 0.998

    /** The same as a continuous decay constant, per second: -ln(0.998) x 1000 ≈ 2.002. */
    val DECAY_PER_SEC: Float = (-ln(DECELERATION_RATE_PER_MS) * 1000.0).toFloat()

    /** UIScrollView's rubber-band constant. */
    const val RUBBER_BAND_C = 0.55f

    /** A fling ends when it is slower than this (px/s): under a fifth of a pixel per frame. */
    const val STOP_VELOCITY = 10f

    /** How far a fling at [velocity] px/s travels before it stops: (v - stop) / k, so v0 = 3000 travels ~1500 px. */
    fun decayDistance(velocity: Float): Float =
        if (abs(velocity) <= STOP_VELOCITY) 0f else sign(velocity) * (abs(velocity) - STOP_VELOCITY) / DECAY_PER_SEC

    /** Position after [seconds] of a fling that started at [velocity]: v0 / k x (1 - e^(-kt)). */
    fun decayOffset(velocity: Float, seconds: Float): Float = velocity / DECAY_PER_SEC * (1f - exp(-DECAY_PER_SEC * seconds))

    /**
     * iOS rubber band: a finger [x] px past the edge moves the content (1 - 1 / (x x 0.55 / d + 1)) x d, where [d] is
     * the viewport size. Odd in [x]; it never reaches d.
     */
    fun rubberBand(x: Float, d: Float, c: Float = RUBBER_BAND_C): Float {
        if (d <= 0f || x == 0f) return 0f
        val a = abs(x)
        return sign(x) * (1f - 1f / (a * c / d + 1f)) * d
    }

    /** The finger travel that gives a rubber-band [offset]: the inverse of [rubberBand]. */
    fun rubberBandInverse(offset: Float, d: Float, c: Float = RUBBER_BAND_C): Float {
        if (d <= 0f || offset == 0f) return 0f
        val o = abs(offset).coerceAtMost(d * MAX_STRETCH)
        return sign(offset) * o / (c * (1f - o / d))
    }

    /** The stretch never reaches the viewport size (keeps the inverse finite). */
    private const val MAX_STRETCH = 0.999f
}

/** iOS deceleration as a Compose decay: v(t) = v0 e^(-kt), stopping below [IosScroll.STOP_VELOCITY]. */
class IosDecaySpec : FloatDecayAnimationSpec {
    private val k = IosScroll.DECAY_PER_SEC
    override val absVelocityThreshold: Float get() = IosScroll.STOP_VELOCITY

    override fun getValueFromNanos(playTimeNanos: Long, initialValue: Float, initialVelocity: Float): Float =
        initialValue + IosScroll.decayOffset(initialVelocity, playTimeNanos.coerceAtMost(getDurationNanos(initialValue, initialVelocity)) / 1e9f)

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: Float, initialVelocity: Float): Float =
        initialVelocity * exp(-k * playTimeNanos / 1e9f)

    override fun getDurationNanos(initialValue: Float, initialVelocity: Float): Long {
        val v = abs(initialVelocity)
        if (v <= absVelocityThreshold) return 0L
        return (ln(v / absVelocityThreshold) / k * 1e9).toLong()
    }

    override fun getTargetValue(initialValue: Float, initialVelocity: Float): Float =
        initialValue + IosScroll.decayDistance(initialVelocity)
}

/**
 * Flings with iOS deceleration. Stops at an edge and hands the velocity it had left to the parent (the rubber
 * band bounces with it). Runs at real speed even when the system animator scale is 0: a fling is direct
 * manipulation, not decoration.
 */
@Stable
class IosFlingBehavior(private val decay: DecayAnimationSpec<Float> = IosDecaySpec().generateDecayAnimationSpec()) : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        if (abs(initialVelocity) <= IosScroll.STOP_VELOCITY) return initialVelocity
        var left = initialVelocity
        var last = 0f
        withContext(RealTime) {
            AnimationState(0f, initialVelocity).animateDecay(decay) {
                val delta = value - last
                val consumed = scrollBy(delta)
                last = value
                left = velocity
                // Hit an edge: stop here and pass the remaining velocity on.
                if (abs(delta - consumed) > 0.5f) cancelAnimation()
            }
        }
        return left
    }
}

/** A remembered [IosFlingBehavior], for LazyColumn, LazyVerticalGrid and verticalScroll's `flingBehavior`. */
@Composable
fun rememberIosFlingBehavior(): FlingBehavior = remember { IosFlingBehavior() }

/**
 * The iOS rubber band at the scroll edges, for the scrollable right after it in the chain (put it first in the
 * scrollable's modifier). Dragging past an edge moves the content by [IosScroll.rubberBand] of the finger travel;
 * dragging back undoes it first; on release it springs back with the release token, and a fling that hits the edge
 * bounces with the velocity it had left. The content moves in a layer (no relayout) and is clipped to the viewport.
 */
@Composable
fun Modifier.rubberBand(orientation: Orientation = Orientation.Vertical): Modifier {
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val band = remember(orientation) { RubberBand(orientation, scope) }
    SideEffect { band.motion = motion }
    val vertical = orientation == Orientation.Vertical
    return this
        .clipToBounds()
        .onSizeChanged { band.viewport = (if (vertical) it.height else it.width).toFloat() }
        .nestedScroll(band)
        .graphicsLayer {
            if (vertical) translationY = band.offset else translationX = band.offset
        }
}

/** verticalScroll with the iOS fling and rubber band, in one modifier. */
@Composable
fun Modifier.iosVerticalScroll(state: ScrollState, enabled: Boolean = true): Modifier =
    rubberBand(Orientation.Vertical).verticalScroll(state, enabled, flingBehavior = rememberIosFlingBehavior())

/**
 * Turns the Android edge glow off for [content] (iOS has none; [rubberBand] replaces it). Provided at the root, so
 * no scrollable in the app glows.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NoOverscrollGlow(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalOverscrollConfiguration provides null, content = content)
}

/** The rubber band's state and its nested-scroll hooks. Main thread only. */
internal class RubberBand(private val orientation: Orientation, private val scope: CoroutineScope) : NestedScrollConnection {
    var motion: MotionPolicy = MotionPolicy.FailSafe
    var viewport = 0f

    /** Current displacement in px (+ = content pulled down/right, past the start edge). Read in the layer. */
    var offset by mutableFloatStateOf(0f)
        private set

    private var settle: Job? = null

    private fun Offset.along() = if (orientation == Orientation.Vertical) y else x
    private fun Velocity.along() = if (orientation == Orientation.Vertical) y else x
    private fun offsetOf(v: Float) = if (orientation == Orientation.Vertical) Offset(0f, v) else Offset(v, 0f)
    private fun velocityOf(v: Float) = if (orientation == Orientation.Vertical) Velocity(0f, v) else Velocity(v, 0f)

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        settle?.cancel()
        val o = offset
        val delta = available.along()
        // Dragging back while stretched: undo the stretch before the list scrolls.
        if (o == 0f || delta == 0f || sign(delta) == sign(o)) return Offset.Zero
        val raw = IosScroll.rubberBandInverse(o, viewport)
        val next = raw + delta
        return if (sign(next) != sign(raw)) {
            offset = 0f
            offsetOf(-raw)
        } else {
            offset = IosScroll.rubberBand(next, viewport)
            available
        }
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        // Flings stop at the edge and bounce in onPostFling; only the finger stretches.
        if (source != NestedScrollSource.UserInput || viewport <= 0f) return Offset.Zero
        val delta = available.along()
        if (delta == 0f) return Offset.Zero
        settle?.cancel()
        offset = IosScroll.rubberBand(IosScroll.rubberBandInverse(offset, viewport) + delta, viewport)
        return available
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (offset == 0f) return Velocity.Zero
        // Released while stretched: spring back, starting with the finger's velocity.
        springBack(available.along())
        return available
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        val v = available.along()
        if (abs(v) <= IosScroll.STOP_VELOCITY || offset != 0f) return Velocity.Zero
        // A fling that hit the edge: bounce out with the velocity it had left, then back.
        springBack(v)
        return available
    }

    private fun springBack(velocity: Float) {
        settle?.cancel()
        val m = motion
        if (m.mode == MotionMode.NONE) {
            offset = 0f
            return
        }
        // Direct manipulation: it runs with reduce motion too. Critically damped in every mode, like UIScrollView's
        // bounce back: it lands on the edge with no speed left instead of hitting it mid-swing. From a fling that
        // hit the edge it goes out with the velocity it had and comes back without crossing.
        val spec = MotionPolicy(moving = false, reduceMotion = false, animate = true).offset(SPRING_BACK)
        val start = offset
        val side = if (start != 0f) sign(start) else sign(velocity)
        settle = scope.launch(RealTime) {
            animate(start, 0f, velocity, spec) { value, _ ->
                // A safety net: a critically damped spring doesn't cross the edge, but a finger's velocity towards
                // it can carry it past; stop there instead of swinging through.
                if (sign(value) != side && value != 0f) {
                    offset = 0f
                    settle?.cancel()
                } else {
                    offset = value
                }
            }
            offset = 0f
        }
    }
}

/** The rubber band's spring back: the release token's response, critically damped in every mode. */
private val SPRING_BACK = Springs.Release.copy(dampingRatio = 1f)

/** Scroll physics run at real speed whatever the animator duration scale: they follow the finger. */
private object RealTime : MotionDurationScale {
    override val scaleFactor: Float get() = 1f
}
