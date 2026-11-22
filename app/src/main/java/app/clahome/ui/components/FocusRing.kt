package app.clahome.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionMode
import app.clahome.ui.motion.MotionPolicy
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.Thresholds
import app.clahome.ui.motion.glideTo
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.theme.LocalInk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * The page's knob focus ring (docs/MOTION.md "Knob focus", REQUIREMENTS F4): ONE ring per page that glides from the
 * focused item to the next on the snappy token, in lists and grids alike. It fades in and settles from 1.04 to 1
 * when it first appears and fades out when the focus clears; while it glides it stays fully opaque, so the
 * selection reads at every frame.
 *
 * Items keep calling `Modifier.focusRing(focused, radius)`. Under a [FocusRingLayer] the focused item reports its
 * bounds to the layer, which draws the ring above the page; elsewhere (the overlays) the item draws its own ring as
 * before. At rest both draw the same pixels: a 4 px silver ring 6 px outside the item and a faint wash over it.
 */

/** The page-level ring under this part of the tree, or null (then each item draws its own ring). */
internal val LocalFocusRingHost = staticCompositionLocalOf<FocusRingHost?> { null }

/**
 * Hosts the knob focus ring for [content] (a page): the ring is drawn over the content at the focused item's bounds.
 * The content gets this layer's constraints as they are (a page root expects tight, full-screen constraints).
 * [inPage]: the knob is at the page's level (its KnobFocus). While it is, the ring stays up even when no item claims it
 * for a moment: focus moving into a grid row that is still being scrolled into view and composed.
 */
@Composable
internal fun FocusRingLayer(modifier: Modifier = Modifier, inPage: () -> Boolean = { false }, content: @Composable () -> Unit) {
    val motion = LocalMotion.current
    val policy by rememberUpdatedState(motion)
    val knobInPage by rememberUpdatedState(inPage)
    val color = LocalInk.current.silver
    val host = rememberFocusRingHost()
    LaunchedEffect(host) { host.follow({ policy }, { knobInPage() }) }
    Box(
        modifier
            .onPlaced { host.coordinates = it }
            .semantics { this[FocusRingProbe] = host.probe }
            .drawWithContent {
                drawContent()
                host.draw(this, color)
            },
        propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(LocalFocusRingHost provides host, content = content)
    }
}

@Composable
private fun rememberFocusRingHost(): FocusRingHost {
    val left = rememberMotionAnimatable(0f, Thresholds.OFFSET_PX)
    val top = rememberMotionAnimatable(0f, Thresholds.OFFSET_PX)
    val right = rememberMotionAnimatable(0f, Thresholds.OFFSET_PX)
    val bottom = rememberMotionAnimatable(0f, Thresholds.OFFSET_PX)
    val radius = rememberMotionAnimatable(0f, Thresholds.OFFSET_PX)
    val scale = rememberMotionAnimatable(1f, Thresholds.SCALE)
    val alpha = rememberMotionAnimatable(0f, Thresholds.ALPHA)
    return remember { FocusRingHost(arrayOf(left, top, right, bottom, radius), scale, alpha) }
}

/**
 * The ring's state. The focused item *claims* the ring (composition) and *places* it (layout). The ring rides on
 * the item it is anchored to plus per-edge deltas that spring to 0: moving to another item re-anchors it and turns
 * the distance into delta, keeping the velocity, so a fast knob turn glides on from wherever the ring is. While its
 * own item moves (the grid scrolling to keep it in view) the ring follows it 1:1. Main thread only.
 */
@Stable
internal class FocusRingHost(
    /** Left, top, right, bottom and corner radius, relative to the anchor. */
    private val deltas: Array<Animatable<Float, AnimationVector1D>>,
    private val ringScale: Animatable<Float, AnimationVector1D>,
    private val alpha: Animatable<Float, AnimationVector1D>,
) {
    var coordinates: LayoutCoordinates? = null

    // What the focused item asked for. The rect is null until the item has been laid out.
    private var claimOwner by mutableStateOf<Any?>(null)
    private var claimRect by mutableStateOf<Rect?>(null)
    private var claimRadius by mutableFloatStateOf(0f)
    private var claimClip by mutableStateOf(NO_CLIP)

    // What the ring is drawn around. Changed by [follow] (a new item) and by [place] (its own item moving).
    private var anchorOwner by mutableStateOf<Any?>(null)
    private var anchorRect by mutableStateOf(Rect.Zero)
    private var anchorRadius by mutableFloatStateOf(0f)

    /** Where a scrolling list or grid cuts the anchor item off (its viewport's edges), as [visibleClip] says. */
    private var anchorClip by mutableStateOf(NO_CLIP)

    fun claim(owner: Any, radius: Float) {
        claimOwner = owner
        claimRect = null
        claimRadius = radius
        claimClip = NO_CLIP
    }

    fun release(owner: Any) {
        if (claimOwner === owner) claimOwner = null
    }

    /** The claiming item was laid out at [item]: its bounds in this layer. */
    fun place(owner: Any, item: LayoutCoordinates) {
        if (claimOwner !== owner) return
        val host = coordinates?.takeIf { it.isAttached } ?: return
        if (!item.isAttached) return
        val r = host.localBoundingBoxOf(item, clipBounds = false)
        val clip = visibleClip(r, host.localBoundingBoxOf(item, clipBounds = true))
        if (r == claimRect && clip == claimClip) return
        claimRect = r
        claimClip = clip
        if (anchorOwner === owner) {
            anchorRect = r
            anchorClip = clip
        }
    }

    /**
     * Follows the claims until cancelled. [policy] is read at each change. [inPage] (observed): the knob is at page
     * level, so a moment with no claim is focus on its way to an item that isn't composed yet, not a clear.
     */
    suspend fun follow(policy: () -> MotionPolicy, inPage: () -> Boolean = { false }) = coroutineScope {
        var hold: Job? = null
        snapshotFlow { Claim(claimOwner, claimRect, claimRadius, claimClip, claimOwner == null && inPage()) }.collect { c ->
            val motion = policy()
            hold?.cancel()
            hold = null
            when {
                c.owner == null && c.held && anchorOwner != null -> {
                    // Stays fully up where it is; the next claim glides from here. If nothing claims it soon (an
                    // item that never comes into view), it fades out after all.
                    hold = launch {
                        delay(HOLD_MS)
                        clearAnchor(motion)
                    }
                }
                c.owner == null -> clearAnchor(motion)
                c.rect == null -> Unit // laid out on this frame; the ring stays where it is until then
                c.owner === anchorOwner -> {
                    anchorRadius = c.radius
                    anchorClip = c.clip
                }
                alpha.value > VISIBLE -> {
                    // Glide: from wherever the ring is now, with the speed it has (also while it fades out after a
                    // clear: it comes back from where it is instead of jumping).
                    val from = floatArrayOf(ringLeft(), ringTop(), ringRight(), ringBottom(), anchorRadius + deltas[4].value)
                    anchorOwner = c.owner
                    anchorRect = c.rect
                    anchorRadius = c.radius
                    anchorClip = c.clip
                    val to = floatArrayOf(c.rect.left, c.rect.top, c.rect.right, c.rect.bottom, c.radius)
                    deltas.forEachIndexed { i, d ->
                        val v = d.velocity
                        val running = d.isRunning
                        d.snapTo(from[i] - to[i])
                        launch { d.glideTo(0f, motion.offset(Springs.Snappy), v, running) }
                    }
                    if (alpha.targetValue != 1f) {
                        val v = alpha.velocity
                        val running = alpha.isRunning
                        launch { alpha.glideTo(1f, motion.alertFade(), v, running) }
                    }
                }
                else -> {
                    // First appearance: right on the item, fading in and settling from 1.04.
                    anchorOwner = c.owner
                    anchorRect = c.rect
                    anchorRadius = c.radius
                    anchorClip = c.clip
                    deltas.forEach { it.snapTo(0f) }
                    if (motion.mode == MotionMode.FULL || motion.mode == MotionMode.MOVING) {
                        ringScale.snapTo(APPEAR_SCALE)
                        launch { ringScale.glideTo(1f, motion.scale(Springs.Snappy), 0f, interrupted = false) }
                    } else {
                        ringScale.snapTo(1f)
                    }
                    // The alert fade: a knob turn is information, legible (0.9) within 150 ms.
                    val v = alpha.velocity
                    val running = alpha.isRunning
                    launch { alpha.glideTo(1f, motion.alertFade(), v, running) }
                }
            }
        }
    }

    /** Focus cleared: the ring fades out where it is (exit). */
    private fun CoroutineScope.clearAnchor(motion: MotionPolicy) {
        anchorOwner = null
        val v = alpha.velocity
        val running = alpha.isRunning
        launch { alpha.glideTo(0f, motion.fade(Springs.Exit), v, running) }
    }

    private fun ringLeft() = anchorRect.left + deltas[0].value
    private fun ringTop() = anchorRect.top + deltas[1].value
    private fun ringRight() = anchorRect.right + deltas[2].value
    private fun ringBottom() = anchorRect.bottom + deltas[3].value

    /**
     * The ring rests on [owner]'s item: anchored there, with nothing left to glide, settle or fade. Then the item
     * draws it itself (pixel for pixel the ring it always drew, clipped by its list) and this layer draws nothing.
     * Read in the draw phase by both, so exactly one of them draws it on every frame.
     */
    fun restsOn(owner: Any): Boolean =
        anchorOwner === owner && claimOwner === owner && alpha.value == 1f && ringScale.value == 1f && deltas.all { it.value == 0f }

    /** The wash and the ring as they are now, in this layer's coordinates (the drawing is the legacy ring's). */
    fun draw(scope: DrawScope, color: Color) = with(scope) {
        val a = alpha.value.coerceIn(0f, 1f)
        if (a <= 0f) return@with
        anchorOwner?.let { if (restsOn(it)) return@with }
        val l = ringLeft()
        val t = ringTop()
        val w = ringRight() - l
        val h = ringBottom() - t
        if (w <= 0f || h <= 0f) return@with
        val r = (anchorRadius + deltas[4].value).coerceAtLeast(0f)
        val s = ringScale.value
        val clip = anchorClip
        when {
            clip == NO_CLIP -> drawScaledRing(l, t, w, h, r, s, color, a)
            clip.isEmpty -> Unit // its item is scrolled out of sight
            // Like the item's own ring was: cut off where its list's viewport cuts the item off.
            else -> clipRect(clip.left, clip.top, clip.right, clip.bottom) { drawScaledRing(l, t, w, h, r, s, color, a) }
        }
    }

    private fun DrawScope.drawScaledRing(l: Float, t: Float, w: Float, h: Float, r: Float, s: Float, color: Color, a: Float) {
        if (s == 1f) {
            drawRing(Offset(l, t), Size(w, h), r, color, a)
        } else {
            scale(s, Offset(l + w / 2f, t + h / 2f)) { drawRing(Offset(l, t), Size(w, h), r, color, a) }
        }
    }

    /** Test hook: the ring's rect (left, top, right, bottom), scale and alpha as drawn now. */
    val probe: () -> FloatArray = { floatArrayOf(ringLeft(), ringTop(), ringRight(), ringBottom(), ringScale.value, alpha.value) }

    private data class Claim(val owner: Any?, val rect: Rect?, val radius: Float, val clip: Rect, val held: Boolean)

    companion object {
        /** The ring settles in from this scale when it first appears. */
        const val APPEAR_SCALE = 1.04f

        /** Above this alpha the ring counts as on screen: a new item glides to, rather than appears. */
        private const val VISIBLE = 0.05f

        /** How long the ring waits, fully up, for the item the knob moved to (a grid row scrolling into view). */
        private const val HOLD_MS = 500L
    }
}

/** Far enough out to never cut the ring: an edge of [visibleClip] that nothing cuts off. */
private const val FAR = 100_000f

/** No viewport cuts the item off. */
internal val NO_CLIP = Rect(-FAR, -FAR, FAR, FAR)

/**
 * The clip for a ring around an item at [bounds] of which [visible] is on screen (both in the ring layer): each edge
 * that a scrolling container cuts off clips the ring there, the others don't clip at all (the ring sits 6 px outside
 * the item). An item scrolled fully out of sight gets an empty clip. Before the ring moved up to the page this was
 * the item's own clip, so the ring looks the same.
 */
internal fun visibleClip(bounds: Rect, visible: Rect): Rect {
    if (visible.isEmpty) return Rect.Zero
    return Rect(
        if (visible.left > bounds.left + CUT) visible.left else -FAR,
        if (visible.top > bounds.top + CUT) visible.top else -FAR,
        if (visible.right < bounds.right - CUT) visible.right else FAR,
        if (visible.bottom < bounds.bottom - CUT) visible.bottom else FAR,
    )
}

/** Less than this (px) cut off counts as not cut off. */
private const val CUT = 0.5f

/** The knob focus wash and ring around an item at [topLeft] of [size] with corner [radius], at [alpha]. */
internal fun DrawScope.drawRing(topLeft: Offset, size: Size, radius: Float, color: Color, alpha: Float) {
    drawRoundRect(color = WASH, topLeft = topLeft, size = size, cornerRadius = CornerRadius(radius), alpha = alpha)
    drawRoundRect(
        color = color,
        topLeft = Offset(topLeft.x + RING_INSET, topLeft.y + RING_INSET),
        size = Size(size.width - 2 * RING_INSET, size.height - 2 * RING_INSET),
        cornerRadius = CornerRadius(radius - RING_INSET),
        style = RING_STROKE,
        alpha = alpha,
    )
}

/** Knob focus wash: 9 % white over the focused item. */
internal val WASH = Color.White.copy(alpha = 0.09f)

/** The ring sits 6 px outside the item... */
internal const val RING_INSET = -6f

/** ...and is 4 px wide. */
internal val RING_STROKE = Stroke(width = 4f)

/** Test hook: the page ring's left, top, right, bottom, scale and alpha (read by the focus motion tests). */
internal val FocusRingProbe = SemanticsPropertyKey<() -> FloatArray>("FocusRingProbe")
