package app.clahome.ui.motion

import android.content.ContentResolver
import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn as fadeInOf
import androidx.compose.animation.fadeOut as fadeOutOf
import androidx.compose.animation.scaleIn as scaleInOf
import androidx.compose.animation.scaleOut as scaleOutOf
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.clahome.core.DrivingState
import app.clahome.core.SpeedSource
import app.clahome.ui.theme.LocalAnimate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlin.math.PI

/*
 * The motion system (docs/MOTION.md, REQUIREMENTS L1-L9): the seven spring tokens, the distances, and a policy that
 * applies the driving and reduce-motion rules. This package is the only place in ui/ that builds animation specs;
 * MotionRulesTest fails on a raw spring(, tween(, easing or Animatable( anywhere else.
 *
 * Read the policy with `val motion = LocalMotion.current`, then ask it for specs and transitions:
 *     animateFloatAsState(target, motion.move(Springs.Snappy))
 *     AnimatedVisibility(visible, enter = motion.slideFromTop(136), exit = motion.slideToTop(136))
 * Every accessor already applies the rules: moving = critically damped and less travel, reduce motion = alpha-only
 * crossfades, screenshot tests (LocalAnimate = false) = snap to the final frame.
 */

/**
 * A spring described the iOS way: [responseSec] is how long it feels, [dampingRatio] how much it overshoots
 * (1 = none). Mass is 1, so stiffness = (2π / response)². [movingDampingRatio] is the damping while moving.
 */
@Immutable
data class SpringToken(val name: String, val responseSec: Float, val dampingRatio: Float, val movingDampingRatio: Float = 1f) {
    /** (2π / response)², in Compose's units (mass 1). */
    val stiffness: Float get() = stiffnessFor(responseSec)
}

/** Stiffness of a mass-1 spring whose undamped period is [responseSec]: (2π / response)². */
fun stiffnessFor(responseSec: Float): Float {
    val omega = 2.0 * PI / responseSec
    return (omega * omega).toFloat()
}

/** The token table of docs/MOTION.md. Nothing else in the UI defines a spring. */
object Springs {
    /** Press-down scale. 0.20 s, no overshoot (stiffness 987). */
    val Press = SpringToken("press", 0.20f, 1.0f)

    /** Spring back after a press. 0.35 s, 0.75 (1.0 moving) (stiffness 322). */
    val Release = SpringToken("release", 0.35f, 0.75f)

    /** Rail indicator, knob focus ring, volume level, banners in, small toggles. 0.30 s, 0.85 (1.0 moving) (439). */
    val Snappy = SpringToken("snappy", 0.30f, 0.85f)

    /** Pages in, call card in, track change, stale/fresh, settle. 0.45 s, no overshoot (195). */
    val Smooth = SpringToken("smooth", 0.45f, 1.0f)

    /** Big surfaces: artwork flight, artwork pause scale, call card to banner. 0.55 s, 0.90 (1.0 moving) (130). */
    val Gentle = SpringToken("gentle", 0.55f, 0.90f)

    /** Parked only: play/pause icon, heart, confirming toggles. 0.40 s, 0.70; becomes [Smooth] while moving (247). */
    val Bouncy = SpringToken("bouncy", 0.40f, 0.70f)

    /** Everything leaving. 0.25 s, no overshoot (632). */
    val Exit = SpringToken("exit", 0.25f, 1.0f)

    val All = listOf(Press, Release, Snappy, Smooth, Gentle, Bouncy, Exit)
}

/** Visibility thresholds (docs/MOTION.md "Tokens"): where a spring counts as settled. */
object Thresholds {
    /** Offsets, in px. (Integer offsets settle at 1 px, the smallest step they have.) */
    const val OFFSET_PX = 0.5f
    const val ALPHA = 0.002f
    const val SCALE = 0.0005f

    /** A 0..1 progress that drives a fade or a roll. */
    const val PROGRESS = ALPHA
    val INT_OFFSET = IntOffset(1, 1)
    val RECT = Rect(OFFSET_PX, OFFSET_PX, OFFSET_PX, OFFSET_PX)
}

/** The distance and scale table of docs/MOTION.md (parked values; [MotionPolicy] gives the moving ones). */
object Distances {
    /** Page shift along the rail direction, parked. 0 while moving. */
    const val PAGE_SHIFT_PX = 24

    /** The page that leaves moves half as far. */
    const val PAGE_EXIT_SHIFT_PX = PAGE_SHIFT_PX / 2

    /** Apps to Settings is a push from the right. */
    const val PUSH_PX = 120

    /** Track change: title and artist shift in the skip direction, parked. 0 while moving. */
    const val TRACK_SHIFT_PX = 24

    /** Banner travel while moving (parked it comes from off the top edge). */
    const val BANNER_MOVING_PX = 40

    /** Press scale for controls whose larger side is at most [PRESS_SMALL_MAX_PX]. */
    const val PRESS_SCALE_SMALL = 0.96f

    /** Press scale for cards and rows larger than [PRESS_SMALL_MAX_PX]. */
    const val PRESS_SCALE_LARGE = 0.98f
    const val PRESS_SMALL_MAX_PX = 200f

    /** The call card arrives from this scale (an iOS alert)... */
    const val CALL_SCALE_PARKED = 1.06f

    /** ...or from this one while moving. */
    const val CALL_SCALE_MOVING = 1.03f

    /** Alerts and the call card leave with this scale. */
    const val EXIT_SCALE = 0.96f

    /** Changed digits roll by this fraction of the font size. */
    const val DIGIT_ROLL_EM = 0.4f

    /** Secondary items follow the primary one by at most this much each... */
    const val STAGGER_MS = 30L

    /** ...and never more than this many in a row. */
    const val STAGGER_MAX = 4

    /** Press scale for an element of [widthPx] x [heightPx] (its larger side decides). */
    fun pressScale(widthPx: Float, heightPx: Float): Float =
        if (maxOf(widthPx, heightPx) <= PRESS_SMALL_MAX_PX) PRESS_SCALE_SMALL else PRESS_SCALE_LARGE
}

/** Which rule set applies, strongest first: tests and snapshots, reduce motion, moving, parked. */
enum class MotionMode {
    /** LocalAnimate = false (screenshot tests): everything snaps to its final frame. */
    NONE,

    /** The system animator duration scale is 0: alpha-only crossfades, no travel, no scale. */
    REDUCED,

    /** Driving: critically damped, bouncy becomes smooth, no travel for pages and tracks, halved overlay travel. */
    MOVING,

    /** Parked: the full token set. */
    FULL,
}

/**
 * The driving and reduce-motion rules in one value (docs/MOTION.md "Driving rules"). Read it with
 * `LocalMotion.current`; every accessor already applies the rules.
 */
@Immutable
data class MotionPolicy(val moving: Boolean, val reduceMotion: Boolean, val animate: Boolean) {

    val mode: MotionMode = when {
        !animate -> MotionMode.NONE
        reduceMotion -> MotionMode.REDUCED
        moving -> MotionMode.MOVING
        else -> MotionMode.FULL
    }

    /** The token as it applies now: moving makes every spring critically damped and turns bouncy into smooth. */
    fun resolve(token: SpringToken): SpringToken = when (mode) {
        MotionMode.MOVING -> if (token == Springs.Bouncy) Springs.Smooth else token.copy(dampingRatio = token.movingDampingRatio)
        else -> token
    }

    /**
     * A movement spec (offset, scale, rotation-free transforms, bounds) for [token]. Reduce motion and tests snap it:
     * the element appears in place and its alpha crossfade, if any, carries the change.
     */
    fun <T> move(token: SpringToken, visibilityThreshold: T? = null): FiniteAnimationSpec<T> = when (mode) {
        MotionMode.NONE, MotionMode.REDUCED -> snap()
        else -> resolve(token).let { spring(it.dampingRatio, it.stiffness, visibilityThreshold) }
    }

    /** A float movement in px (translation): settles at [Thresholds.OFFSET_PX]. */
    fun offset(token: SpringToken): FiniteAnimationSpec<Float> = move(token, Thresholds.OFFSET_PX)

    /** A scale: settles at [Thresholds.SCALE]. */
    fun scale(token: SpringToken): FiniteAnimationSpec<Float> = move(token, Thresholds.SCALE)

    /** An integer offset, for slide transitions and Modifier.offset { }. */
    fun intOffset(token: SpringToken): FiniteAnimationSpec<IntOffset> = move(token, Thresholds.INT_OFFSET)

    /** Bounds (shared elements). */
    fun rect(token: SpringToken): FiniteAnimationSpec<Rect> = move(token, Thresholds.RECT)

    /**
     * An alpha (or any 0..1 progress) spec. Reduce motion keeps it as a short crossfade (about 150 ms, never
     * overshooting), tests snap it.
     */
    fun fade(token: SpringToken = Springs.Smooth): FiniteAnimationSpec<Float> = when (mode) {
        MotionMode.NONE -> snap()
        MotionMode.REDUCED -> spring(1f, REDUCED_FADE_STIFFNESS, Thresholds.ALPHA)
        else -> resolve(token).let { spring(it.dampingRatio, it.stiffness, Thresholds.ALPHA) }
    }

    /**
     * Alerts (safety, warnings, the call card's backdrop): alpha reaches 0.9 within 150 ms, moving or parked, and
     * never overshoots (docs/MOTION.md "Driving rules"). The press token, critically damped, gets there in 124 ms,
     * counted from the first frame drawn after the trigger: the spec starts one frame ahead ([leading]), because a
     * transition or an Animatable shows its start value on that frame. glideTo and animateToLeading take it as is.
     */
    fun alertFade(): FiniteAnimationSpec<Float> = when (mode) {
        MotionMode.NONE -> snap()
        else -> leading(spring(1f, Springs.Press.stiffness, Thresholds.ALPHA))
    }

    /** Colour crossfade over [ms], ease-in-out (song colours: card tint 900, glow 1500). Tests snap it. */
    fun <T> colorSpec(ms: Int): FiniteAnimationSpec<T> = if (mode == MotionMode.NONE) snap() else tween(ms, easing = EaseInOut)

    /** Status colours (the car card turning amber or red, stale values greying): 300 ms. */
    fun <T> statusColorSpec(): FiniteAnimationSpec<T> = colorSpec(STATUS_COLOR_MS)

    // ---- Distances, as they apply now ----

    /** Page shift along the rail: 24 px parked, nothing while moving or with reduce motion. */
    val pageShiftPx: Int get() = if (mode == MotionMode.FULL) Distances.PAGE_SHIFT_PX else 0

    /** Track change text shift: 24 px parked, nothing while moving or with reduce motion. */
    val trackShiftPx: Int get() = if (mode == MotionMode.FULL) Distances.TRACK_SHIFT_PX else 0

    /** Banner travel: from off the top edge ([offscreenPx]) parked, 40 px moving, nothing with reduce motion. */
    fun bannerTravelPx(offscreenPx: Int): Int = when (mode) {
        MotionMode.FULL -> offscreenPx
        MotionMode.MOVING -> minOf(offscreenPx, Distances.BANNER_MOVING_PX)
        else -> 0
    }

    /** Volume bar travel: from off the right edge, moving too (it is small); nothing with reduce motion. */
    fun edgeTravelPx(offscreenPx: Int): Int = if (mode == MotionMode.FULL || mode == MotionMode.MOVING) offscreenPx else 0

    /** The call card's arrival scale: 1.06 parked, 1.03 moving, none with reduce motion. */
    val callArrivalScale: Float get() = when (mode) {
        MotionMode.FULL -> Distances.CALL_SCALE_PARKED
        MotionMode.MOVING -> Distances.CALL_SCALE_MOVING
        else -> 1f
    }

    /** Delay before secondary item [index] (0 = the primary one): 30 ms steps, at most 4, never while moving. */
    fun staggerMs(index: Int): Long = if (mode == MotionMode.FULL) index.coerceIn(0, Distances.STAGGER_MAX) * Distances.STAGGER_MS else 0L

    /** Shared elements (the artwork flight, the call morph) run only parked, animating and without reduce motion. */
    val sharedElements: Boolean get() = mode == MotionMode.FULL

    // ---- Ready-made transitions for AnimatedContent and AnimatedVisibility ----
    // Every spec in them starts one frame ahead ([leading]): a Transition starts its clock only on the frame after the
    // change, so without the lead the first frame after a page change, a banner or a track change would show nothing.

    /** Fade in on [token] (smooth by default). */
    fun fadeIn(token: SpringToken = Springs.Smooth): EnterTransition = fadeInOf(leading(fade(token)))

    /** Fade out on the exit token. */
    fun fadeOut(token: SpringToken = Springs.Exit): ExitTransition = fadeOutOf(leading(fade(token)))

    /**
     * A page's fade in: the critically damped press curve (the alert timing), so the new page is legible (alpha 0.9)
     * in about 120 ms. Pages are see-through cards over the glow: on the smooth fade, old and new would cover only
     * about 60 % between them mid-fade, a dip with two layouts of text on top of each other (docs/MOTION.md
     * "Deviations": page alpha on press, page movement on smooth / exit).
     */
    private fun pageFadeIn(): EnterTransition = fadeInOf(alertFade())

    /** A page's fade out, on the same press curve: under 0.1 by about 100 ms, so the ghost under the new page is faint. */
    private fun pageFadeOut(): ExitTransition = fadeOutOf(leading(fade(Springs.Press)))

    /**
     * Fade through (a page change while moving, with reduce motion, or with no direction): the new page fades in
     * while the old one fades out, both on the press curve, so together they always cover more than 90 %. No size
     * animation, so nothing is laid out per frame.
     */
    fun fadeThrough(): ContentTransform = ContentTransform(pageFadeIn(), pageFadeOut(), sizeTransform = null)

    /** Fade in with the alert timing: legible (alpha 0.9) within 150 ms, never overshooting. */
    fun alertFadeIn(): EnterTransition = fadeInOf(alertFade())

    /** Like [fadeThrough], with the alert timing: the new content is legible within 150 ms. */
    fun alertFadeThrough(): ContentTransform = ContentTransform(fadeInOf(alertFade()), fadeOut(), sizeTransform = null)

    /**
     * Drops in from the top edge: [offscreenPx] is how far up the element must start to be off screen (its bottom
     * edge). Moving it travels 40 px. Fades in with the alert timing, so a banner is legible within 150 ms.
     */
    fun slideFromTop(offscreenPx: Int, token: SpringToken = Springs.Snappy): EnterTransition {
        val travel = bannerTravelPx(offscreenPx)
        val fadeIn = fadeInOf(alertFade())
        return if (travel == 0) fadeIn else slideInVertically(leading(intOffset(token))) { -travel } + fadeIn
    }

    /** Slides back up off the top edge (exit token), the reverse of [slideFromTop]. */
    fun slideToTop(offscreenPx: Int): ExitTransition {
        val travel = bannerTravelPx(offscreenPx)
        return if (travel == 0) fadeOut() else slideOutVertically(leading(intOffset(Springs.Exit))) { -travel } + fadeOut()
    }

    /** Slides in from the end (right) edge: [offscreenPx] is the distance to be fully off screen. */
    fun slideFromEnd(offscreenPx: Int, token: SpringToken = Springs.Snappy): EnterTransition {
        val travel = edgeTravelPx(offscreenPx)
        return if (travel == 0) fadeIn(token) else slideInHorizontally(leading(intOffset(token))) { travel } + fadeIn(token)
    }

    /** Slides back out to the end edge (exit token). */
    fun slideToEnd(offscreenPx: Int): ExitTransition {
        val travel = edgeTravelPx(offscreenPx)
        return if (travel == 0) fadeOut() else slideOutHorizontally(leading(intOffset(Springs.Exit))) { travel } + fadeOut()
    }

    /**
     * Scales in from [from] while fading in (an iOS alert). By default the call card's arrival: 1.06 parked,
     * 1.03 moving. Reduce motion: a crossfade only. The alpha uses the alert timing.
     */
    fun scaleIn(
        from: Float = callArrivalScale,
        token: SpringToken = Springs.Smooth,
        origin: TransformOrigin = TransformOrigin.Center,
    ): EnterTransition {
        val start = if (mode == MotionMode.MOVING && from > 1f) minOf(from, Distances.CALL_SCALE_MOVING) else from
        val fadeIn = fadeInOf(alertFade())
        return if (mode == MotionMode.REDUCED || mode == MotionMode.NONE || start == 1f) fadeIn else scaleInOf(leading(scale(token)), start, origin) + fadeIn
    }

    /** Fades out with a slight shrink (0.96) on the exit token: a call that ended, an alert dismissed. */
    fun scaleOut(to: Float = Distances.EXIT_SCALE, origin: TransformOrigin = TransformOrigin.Center): ExitTransition =
        if (mode == MotionMode.REDUCED || mode == MotionMode.NONE) fadeOut() else scaleOutOf(leading(scale(Springs.Exit)), to, origin) + fadeOut()

    /**
     * A page change along the rail. [direction] > 0 = going down the rail (the new page rises), < 0 = going up (it
     * drops), 0 = no direction (a crossfade). The new page shifts [Distances.PAGE_SHIFT_PX] in (smooth) and the old
     * one half as far out (exit); both alphas run on the press curve ([fadeThrough]). Moving or with reduce motion: a
     * crossfade only.
     */
    fun pageShift(direction: Int): ContentTransform {
        val shift = pageShiftPx
        if (direction == 0 || shift == 0) return fadeThrough()
        val sign = if (direction > 0) 1 else -1
        val exitShift = shift / 2
        return ContentTransform(
            slideInVertically(leading(intOffset(Springs.Smooth))) { sign * shift } + pageFadeIn(),
            slideOutVertically(leading(intOffset(Springs.Exit))) { -sign * exitShift } + pageFadeOut(),
            sizeTransform = null,
        )
    }

    /**
     * A push (Apps to Settings): the new page comes [Distances.PUSH_PX] from the right ([direction] > 0) or the left
     * (going back); the old one moves a third of that the other way and fades. Moving or reduce motion: a crossfade.
     */
    fun push(direction: Int): ContentTransform {
        if (mode != MotionMode.FULL || direction == 0) return fadeThrough()
        val sign = if (direction > 0) 1 else -1
        return ContentTransform(
            slideInHorizontally(leading(intOffset(Springs.Smooth))) { sign * Distances.PUSH_PX } + pageFadeIn(),
            slideOutHorizontally(leading(intOffset(Springs.Exit))) { -sign * Distances.PUSH_PX / 3 } + pageFadeOut(),
            sizeTransform = null,
        )
    }

    companion object {
        /** No provider (a composable rendered on its own): fail closed, as if moving. */
        val FailSafe = MotionPolicy(moving = true, reduceMotion = false, animate = true)

        /** Unknown speed counts as moving: no current speed from CAN or GPS (fail closed, like the lockouts). */
        fun movingFor(state: DrivingState): Boolean = state.moving || state.speedSource == SpeedSource.NONE

        /** The policy for the car's [state], the system animator duration scale and LocalAnimate. */
        fun of(state: DrivingState, reduceMotion: Boolean, animate: Boolean) =
            MotionPolicy(moving = movingFor(state), reduceMotion = reduceMotion, animate = animate)
    }
}

/** Time-based colour crossfades only (the one allowed tween): ease-in-out, CSS's `ease-in-out`. */
private val EaseInOut = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

private const val STATUS_COLOR_MS = 300

/** The music card's song tint crossfade (Home and Media): the card lands first... */
const val CARD_TINT_MS = 900

/** ...and the room's glow follows. */
const val GLOW_COLOR_MS = 1_500

/** Reduce motion's crossfade: critically damped, alpha within 0.002 of its target in about 150 ms. */
private val REDUCED_FADE_STIFFNESS = stiffnessFor(0.11f)

/** The motion rules for this part of the tree. Provided once per composition root by [ProvideMotion]. */
val LocalMotion = compositionLocalOf { MotionPolicy.FailSafe }

/**
 * Provides [LocalMotion] for a composition root (HomeActivity's UI, the overlay window outside Home). [driving] is
 * the same state the lockouts use; only a change of the policy itself recomposes, never a speed update.
 * Reduce motion is read off the main thread, and again on every resume.
 */
@Composable
fun ProvideMotion(driving: State<DrivingState>, io: CoroutineDispatcher, content: @Composable () -> Unit) {
    val animate = LocalAnimate.current
    val reduce = rememberReduceMotion(io)
    val policy by remember(animate) { derivedStateOf { MotionPolicy.of(driving.value, reduce.value, animate) } }
    CompositionLocalProvider(LocalMotion provides policy, content = content)
}

/** True while the system animator duration scale is 0 (Developer options). Read on [io], refreshed on resume. */
@Composable
fun rememberReduceMotion(io: CoroutineDispatcher): State<Boolean> {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state = remember { mutableStateOf(false) }
    LaunchedEffect(lifecycle, resolver) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            state.value = withContext(io) { readReduceMotion(resolver) }
        }
    }
    return state
}

/** Settings.Global.ANIMATOR_DURATION_SCALE == 0. Any failure reads as "not reduced". */
fun readReduceMotion(resolver: ContentResolver): Boolean =
    runCatching { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)

// ---- Animatable helpers (Animatable( is only built here) ----

/** A remembered float [Animatable] starting at [initial]; animate it with [springTo] or [fadeTo]. */
@Composable
fun rememberMotionAnimatable(initial: Float, visibilityThreshold: Float = Thresholds.PROGRESS): Animatable<Float, AnimationVector1D> =
    remember { Animatable(initial, visibilityThreshold) }

/**
 * Springs to [target] on [token] under [motion] (movement: snaps with reduce motion and in tests). Keeps velocity
 * when retargeted. [threshold]: [Thresholds.OFFSET_PX] for px, [Thresholds.SCALE] for a scale.
 */
suspend fun Animatable<Float, AnimationVector1D>.springTo(target: Float, token: SpringToken, motion: MotionPolicy, threshold: Float = Thresholds.OFFSET_PX) {
    animateTo(target, motion.move(token, threshold))
}

/** Fades (or drives a 0..1 progress) to [target] on [token] under [motion]: a short crossfade with reduce motion. */
suspend fun Animatable<Float, AnimationVector1D>.fadeTo(target: Float, token: SpringToken, motion: MotionPolicy) {
    animateTo(target, motion.fade(token))
}

/** The unit's panel refresh rate (measured on the car, docs/PERFORMANCE.md): 47.35 Hz, not 60. */
const val DISPLAY_HZ = 47.35f

/** One frame of the unit's 47.35 Hz panel, 21.1 ms: the frame budget, and the press feedback's one-frame lead. */
const val FRAME_NANOS = 21_119_324L
