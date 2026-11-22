package app.clahome.ui.pages

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.offset
import app.clahome.ui.STALE_ALPHA
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionMode
import app.clahome.ui.motion.SWAP_POINT
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.animateToLeading
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.motion.swapInAlpha
import app.clahome.ui.motion.swapOutAlpha
import app.clahome.ui.motion.iosVerticalScroll
import app.clahome.ui.theme.px

/*
 * The pages' share of docs/MOTION.md: the iOS list physics with room for the knob focus ring, the stale-data fade,
 * and the small reveal used by the setup code. Every spec comes from LocalMotion (MotionRulesTest).
 */

/**
 * How far a list's clip reaches past its laid-out bounds: the knob focus ring is drawn 6 px outside a row (plus its
 * 4 px stroke straddling that line), and the rubber band's clip must never cut it.
 */
internal const val LIST_BLEED_PX = 8

/**
 * A vertical list with the iOS fling and rubber band (docs/MOTION.md "Lists and grids", REQUIREMENTS L5): 1:1 drag,
 * iOS deceleration, a stretch at the edges that springs back on release. The scroll viewport (and so its clip) is
 * [LIST_BLEED_PX] larger on every side than the element, and the content is inset by the same amount, so the rows sit
 * exactly where they would without the list and their focus rings are never clipped. Put it where the plain Column's
 * size modifiers end; the content goes inside a Column that this modifies.
 */
@Composable
internal fun Modifier.iosList(state: ScrollState): Modifier = this
    .bleed(LIST_BLEED_PX)
    .iosVerticalScroll(state)
    .padding(LIST_BLEED_PX.px)

/** Lays the rest of the chain out [px] larger on every side, centred on this element's own bounds. */
private fun Modifier.bleed(px: Int): Modifier = layout { measurable, constraints ->
    val extra = px * 2
    val placeable = measurable.measure(constraints.offset(extra, extra))
    val w = (placeable.width - extra).coerceAtLeast(constraints.minWidth)
    val h = (placeable.height - extra).coerceAtLeast(constraints.minHeight)
    layout(w, h) { placeable.place(-extra / 2, -extra / 2) }
}

/** Test hook: the current opacity of the stale-data fade (1 = live, [STALE_ALPHA] = stale). Never read by the UI. */
internal val StaleFade = SemanticsPropertyKey<() -> Float>("StaleFade")

/**
 * Car values that are no longer live (E6) grey over 300 ms (docs/MOTION.md "Stale data", the status colour timing),
 * and fresh data restores them the same way. Tests snap it.
 */
@Composable
internal fun rememberStaleAlpha(stale: Boolean): State<Float> =
    animateFloatAsState(if (stale) STALE_ALPHA else 1f, LocalMotion.current.statusColorSpec(), label = "stale")

/**
 * Draws the element at [alpha] (read in the draw phase, so the fade never recomposes). Like Modifier.alpha it clips to
 * its bounds while it is faded; at full opacity it draws exactly as without it. Put it after the offset and size.
 */
internal fun Modifier.staleLayer(alpha: State<Float>): Modifier {
    val probe: () -> Float = { alpha.value }
    return semantics { this[StaleFade] = probe }
        .graphicsLayer {
            val a = alpha.value
            this.alpha = a
            clip = a < 1f
        }
}

/** The setup code's QR appears from this scale (docs/MOTION.md: small and quiet, 0.94 to 1.06). */
internal const val REVEAL_FROM_SCALE = 0.96f

/** Reveal progress at which the old content has faded out and the new one starts to fade in (a swap in place). */
internal const val REVEAL_SWAP = SWAP_POINT

/** Test hook: the setup code's reveal progress (0 = hidden, 1 = shown). Never read by the UI. */
internal val RevealProgress = SemanticsPropertyKey<() -> Float>("RevealProgress")

/**
 * The progress of a reveal in place, 0 (hidden) to 1 (shown): the smooth token when showing, the exit token when
 * hiding, started one frame ahead so the first frame after the tap already moves. One value drives both sides (see
 * [revealOutAlpha] and [revealInAlpha]), so reversing it halfway carries on from where it is. Reduce motion: the short
 * crossfade; tests: a snap.
 */
@Composable
internal fun rememberRevealProgress(shown: Boolean): Animatable<Float, AnimationVector1D> {
    val motion = LocalMotion.current
    val progress = rememberMotionAnimatable(if (shown) 1f else 0f)
    LaunchedEffect(shown, motion) {
        val target = if (shown) 1f else 0f
        if (motion.mode == MotionMode.NONE) progress.snapTo(target)
        else progress.animateToLeading(target, motion.fade(if (shown) Springs.Smooth else Springs.Exit))
    }
    return progress
}

/** The content being replaced: fully drawn at 0, gone by [REVEAL_SWAP], so it never double-exposes with the new. */
internal fun revealOutAlpha(progress: Float): Float = swapOutAlpha(progress)

/** The revealed content: invisible until [REVEAL_SWAP], fully drawn at 1. */
internal fun revealInAlpha(progress: Float): Float = swapInAlpha(progress)

/**
 * The revealed content's layer: it fades in and settles from [REVEAL_FROM_SCALE] (alpha only with reduce motion),
 * read in the draw phase so the reveal never recomposes.
 */
internal fun Modifier.revealIn(progress: Animatable<Float, AnimationVector1D>, scaled: Boolean): Modifier = graphicsLayer {
    val a = revealInAlpha(progress.value)
    alpha = a
    if (scaled) {
        val s = REVEAL_FROM_SCALE + (1f - REVEAL_FROM_SCALE) * a
        scaleX = s
        scaleY = s
    }
}

/** The replaced content's layer: it fades out (and back in when the reveal is hidden). Draw-phase read. */
internal fun Modifier.revealOut(progress: Animatable<Float, AnimationVector1D>): Modifier = graphicsLayer {
    alpha = revealOutAlpha(progress.value)
}

/** Remembers the last value of [value] that [keep] accepts, so a leaving element can still draw what it showed. */
@Composable
internal fun <T> rememberLast(value: T, keep: (T) -> Boolean): T {
    val last = remember { arrayOfNulls<Any?>(1) }
    if (keep(value)) last[0] = value
    @Suppress("UNCHECKED_CAST")
    return (last[0] ?: value) as T
}

/**
 * The theme's icon with a tint that may be animating (a status colour crossfade): the colour is read in the draw
 * phase, so the crossfade redraws the icon without recomposing it. Draws exactly like [app.clahome.ui.theme.Icon].
 */
@Composable
internal fun TintIcon(vector: ImageVector, size: Int, tint: State<Color>, modifier: Modifier = Modifier) {
    val painter = rememberVectorPainter(vector)
    val filter = remember { TintFilter() }
    Spacer(
        modifier.size(size.px).drawBehind {
            with(painter) { draw(this@drawBehind.size, colorFilter = filter.of(tint.value)) }
        },
    )
}

/** One tint filter per colour: rebuilt only when the colour changes, never on a plain redraw. */
private class TintFilter {
    private var color = Color.Unspecified
    private var filter: ColorFilter? = null

    fun of(c: Color): ColorFilter = filter?.takeIf { c == color } ?: ColorFilter.tint(c).also {
        color = c
        filter = it
    }
}
