package app.clahome.ui.overlay

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.util.lerp
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.Thresholds
import app.clahome.ui.motion.leading
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import kotlin.math.min

/*
 * Call answered (docs/MOTION.md "Catalogue"): the call card morphs into the active-call banner on the gentle token
 * while their contents crossfade (smooth in, exit out). Shared bounds, drawn in the draw phase:
 *  - the surface: one rounded rect whose bounds and corner radius go from the card's to the banner's. The side being
 *    entered draws it and the leaving side hides its own, so there is always exactly one surface;
 *  - the contents: each is laid out once, at its own size, and drawn scaled to fit the moving bounds, centred in them
 *    (never relaid out per frame, so no text reflows). The leaving contents fade out above the entering ones.
 * It runs on the call AnimatedContent's own transition, so a call that ends halfway through the morph, or a morph
 * that reverses, continues from where it is. Parked only: while moving, with reduce motion and in tests the two
 * simply crossfade in place.
 *
 * Not Compose's SharedTransitionLayout: on the unit's SDK 28 its GraphicsLayer can only draw into a hardware canvas,
 * so the owner's recordings (drawn in software from the paused test clock) could never show the morph; and it records
 * and redraws both contents into an overlay on every frame, where this is two layer transforms and one rect on the
 * MT6771's weak GPU.
 */

/** Where the call's two surfaces live, in screen px. The card's height comes from its layout. */
@Stable
internal class CallMorphGeometry {
    val cardHeight: MutableIntState = mutableIntStateOf(0)

    val card: Rect
        get() = Rect(
            OverlayGeometry.CALL_X.toFloat(),
            OverlayGeometry.CALL_TOP.toFloat(),
            (OverlayGeometry.CALL_X + OverlayGeometry.CALL_W).toFloat(),
            (OverlayGeometry.CALL_TOP + cardHeight.intValue).toFloat(),
        )

    val banner: Rect = Rect(
        OverlayGeometry.CALL_BANNER_X.toFloat(),
        OverlayGeometry.CALL_BANNER_TOP.toFloat(),
        (OverlayGeometry.CALL_BANNER_X + OverlayGeometry.CALL_BANNER_W).toFloat(),
        (OverlayGeometry.CALL_BANNER_TOP + OverlayGeometry.CALL_BANNER_H).toFloat(),
    )
}

/** Which of the call's two surfaces an element is. */
internal enum class CallSide(val radiusPx: Float) {
    CARD(CALL_CARD_RADIUS_PX.toFloat()),
    BANNER(CALL_BANNER_RADIUS_PX.toFloat()),
    ;

    val other: CallSide get() = if (this == CARD) BANNER else CARD

    fun rect(g: CallMorphGeometry): Rect = if (this == CARD) g.card else g.banner
}

internal const val CALL_CARD_RADIUS_PX = 32
internal const val CALL_BANNER_RADIUS_PX = 28

/** The call card's and the banner's surface colour. */
internal val CallSurface = Color(0xF718181C)

/**
 * One side of the morph. [place] is where the side is: 1 at its own bounds, 0 at the other side's. [morphing] is
 * true only while the morph runs (it changes twice per answer, never per frame), [drawsSurface] for the side being
 * entered.
 */
@Stable
internal class CallMorph(
    val side: CallSide,
    private val geometry: CallMorphGeometry,
    private val place: State<Float>,
    val morphing: Boolean,
    val drawsSurface: Boolean,
) {
    val self: Rect get() = side.rect(geometry)

    /** The surface's bounds at this frame, in screen px. */
    fun bounds(): Rect = lerp(side.other.rect(geometry), self, place.value)

    fun radius(): Float = lerp(side.other.radiusPx, side.radiusPx, place.value)
}

/**
 * The morph state of [side] in the call AnimatedContent whose content [transition] belongs to: it travels on the
 * gentle token from the other side's bounds to its own when it is entered, and from its own towards the other's when
 * it leaves.
 */
@Composable
internal fun rememberCallMorph(side: CallSide, geometry: CallMorphGeometry, transition: Transition<EnterExitState>): CallMorph {
    val motion = LocalMotion.current
    val on = motion.sharedElements
    val place = transition.animateFloat(
        transitionSpec = { leading(motion.move(Springs.Gentle, Thresholds.PROGRESS)) },
        label = "call-morph",
    ) { if (!on || it == EnterExitState.Visible) 1f else 0f }
    val morphing = on && transition.currentState != transition.targetState
    val enters = transition.targetState == EnterExitState.Visible
    return remember(side, geometry, place, morphing, enters) { CallMorph(side, geometry, place, morphing, enters) }
}

/**
 * The contents' alpha in the call AnimatedContent: parked they crossfade inside the morph (smooth in, exit out);
 * otherwise the whole card or banner crossfades in place, coming in with the alert timing (legible within 150 ms).
 */
@Composable
internal fun callContentAlpha(transition: Transition<EnterExitState>): State<Float> {
    val motion = LocalMotion.current
    return transition.animateFloat(
        transitionSpec = {
            when {
                targetState != EnterExitState.Visible -> leading(motion.fade(Springs.Exit))
                motion.sharedElements -> leading(motion.fade(Springs.Smooth))
                else -> motion.overlayFade(arriving = true)
            }
        },
        label = "call-content-alpha",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
}

/**
 * The surface of [morph]'s side: at rest the plain rounded surface; while morphing, the moving rect (on the side
 * being entered) or nothing (the leaving side).
 */
@Composable
internal fun Modifier.callSurface(morph: CallMorph, side: CallSide): Modifier {
    val shape = RoundedCornerShape(side.radiusPx.px)
    val border = 1.px
    return when {
        !morph.morphing -> background(CallSurface, shape).border(border, Tokens.CardBorder, shape)
        morph.drawsSurface -> movingSurface(morph)
        else -> this
    }
}

/** The surface at the morph's bounds of this frame (drawn relative to the side's own place). */
private fun Modifier.movingSurface(morph: CallMorph): Modifier = drawBehind {
    val b = morph.bounds()
    val s = morph.self
    val r = morph.radius()
    val w = BORDER.width
    val topLeft = Offset(b.left - s.left, b.top - s.top)
    drawRoundRect(CallSurface, topLeft, b.size, CornerRadius(r))
    drawRoundRect(
        Tokens.CardBorder,
        topLeft + Offset(w / 2f, w / 2f),
        Size(b.width - w, b.height - w),
        CornerRadius(r - w / 2f),
        style = BORDER,
    )
}

/** The surface's 1 px border. */
private val BORDER = Stroke(width = 1f)

/**
 * The contents of [morph]'s side: drawn with [alpha], and while morphing scaled uniformly to fit the moving bounds and
 * centred in them. Read in the draw phase only. The node must span its side's whole surface.
 */
internal fun Modifier.callContent(morph: CallMorph, alpha: State<Float>?): Modifier = this
    .semantics { this[CallMorphKey] = { CallMorphFrame(morph.side, morph.bounds(), morph.morphing, alpha?.value ?: 1f) } }
    .graphicsLayer {
        if (!morph.morphing) return@graphicsLayer
        val s = morph.self
        if (s.width <= 0f || s.height <= 0f) return@graphicsLayer
        val b = morph.bounds()
        val k = min(b.width / s.width, b.height / s.height)
        scaleX = k
        scaleY = k
        translationX = b.left + (b.width - s.width * k) / 2f - s.left
        translationY = b.top + (b.height - s.height * k) / 2f - s.top
        transformOrigin = TransformOrigin(0f, 0f)
    }
    // The fade is its own layer inside the moving one, so it moves with it (see overlayLayer).
    .graphicsLayer { this.alpha = alpha?.value ?: 1f }

/** One frame of a morph side, for tests: the surface's bounds (screen px), whether it is morphing, the contents' alpha. */
@Immutable
internal data class CallMorphFrame(val side: CallSide, val bounds: Rect, val morphing: Boolean, val contentAlpha: Float)

/** Test hook on each side's contents. */
internal val CallMorphKey = SemanticsPropertyKey<() -> CallMorphFrame>("CallMorph")
