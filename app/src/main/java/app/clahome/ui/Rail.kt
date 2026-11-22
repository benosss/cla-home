package app.clahome.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import app.clahome.core.Page
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.tap
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionMode
import app.clahome.ui.motion.MotionPolicy
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.Thresholds
import app.clahome.ui.motion.glideTo
import app.clahome.ui.motion.motionLayer
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.text
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The rail at the right edge, nearest the driver (right-hand drive; owner decision 2026-11-21): five icon-only items,
 * Home to Apps top to bottom; the clock sits on top on every page except Home (A5).
 * Long-pressing Home turns the screen off through the stock `main_close_screen` command (B14).
 *
 * Motion (docs/MOTION.md "Rail item change"): ONE metal pill glides from the old item to the new one on the snappy
 * token, and each icon turns from silver to dark exactly where the pill covers it, so the tints cross over as it
 * passes. Leaving Home brings the rail clock in: parked, the items glide to their new places (snappy) while the clock
 * fades in, instead of jumping; while moving (and with reduce motion) the items take their places at once and only the
 * clock fades (one thing moves at a time, and nothing travels beside the driver), with the pill gliding on from where
 * it was drawn. At rest it is the v2 rail with round-3 sizes (owner decision 2026-11-22): a metal 96 px pill behind
 * the active icon, 46 px icons ([RailSpec]).
 * Everything animated is read in the placement or draw phase: a glide never recomposes the rail.
 * [selected] is the item the pill goes to: the page's, or the tab a fast knob spin is heading for (the page follows
 * when the spin stops). [modifier] goes right after the card's position (the boot settle layer).
 */
@Composable
internal fun Rail(page: Page, onSelect: (Page) -> Unit, onHomeLongPress: () -> Unit, modifier: Modifier = Modifier, selected: Page = page) {
    val ink = LocalInk.current
    val motion = LocalMotion.current
    val policy by rememberUpdatedState(motion)
    val active = Page.rail.indexOf(NavigatorImpl.railPageOf(selected))
    val withClock = page != Page.HOME
    val delta = rememberMotionAnimatable(0f, Thresholds.OFFSET_PX)
    val presence = rememberMotionAnimatable(if (withClock) 1f else 0f, Thresholds.PROGRESS)
    val clockAlpha = rememberMotionAnimatable(if (withClock) 1f else 0f, Thresholds.ALPHA)
    val state = remember { RailMotion(active, withClock, delta, presence, clockAlpha) }
    val target by rememberUpdatedState(RailTarget(active, withClock))
    // One collector for the rail's life: a new target interrupts the running glide with the speed it has.
    LaunchedEffect(state) { state.follow({ target }, { policy }) }

    ClaCard(
        Modifier.offset(Tokens.RAIL_X.px, Tokens.PAD.px).then(modifier).size(Tokens.RAIL_W.px, Tokens.USABLE_H.px),
        padding = RailSpec.SIDE_PAD,
        paddingTop = RailSpec.END_PAD,
    ) {
        Layout(
            content = {
                // First, so it draws behind the icons.
                Box(
                    Modifier
                        .layoutId(PILL)
                        .motionLayer(translationY = state.pillYProvider)
                        .size(RailSpec.ITEM.px)
                        .background(ink.metal, RoundedCornerShape(RailSpec.RADIUS.px)),
                )
                if (withClock || !state.clockGone) {
                    val wall by rememberWallTime()
                    BasicText(
                        Format.time(wall, is24Hour()),
                        style = text(26, FontWeight.SemiBold),
                        // One text: it fades without an offscreen buffer.
                        modifier = Modifier.layoutId(CLOCK).motionLayer(alpha = state.clockAlphaProvider, modulateAlpha = true),
                    )
                }
                Page.rail.forEachIndexed { i, p ->
                    RailItem(
                        icon = railIcon(p),
                        label = railLabel(p),
                        modifier = Modifier.layoutId(i),
                        drawIcon = state.silverIcons[i],
                        drawDarkIcon = state.darkIcons[i],
                        onLongClick = if (p == Page.HOME) onHomeLongPress else null,
                        onClick = { onSelect(p) },
                    )
                }
            },
            // Vertical padding 36 top and bottom (the card's own bottom padding is the side padding).
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = (RailSpec.END_PAD - RailSpec.SIDE_PAD).px)
                .semantics { this[RailPillY] = state.pillYProvider },
        ) { measurables, constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val pill = measurables.first { it.layoutId == PILL }.measure(loose)
            val clock = measurables.firstOrNull { it.layoutId == CLOCK }?.measure(loose)
            val items = Array(Page.rail.size) { i -> measurables.first { it.layoutId == i }.measure(loose) }
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            val g = state.geometry
            // The two rest layouts, exactly as the v2 Column(SpaceBetween) placed them: without and with the clock.
            with(Arrangement.SpaceBetween) {
                arrange(h, IntArray(items.size) { items[it].height }, g.home)
                if (clock != null) {
                    val withIt = IntArray(items.size + 1)
                    arrange(h, IntArray(items.size + 1) { if (it == 0) clock.height else items[it - 1].height }, withIt)
                    for (i in items.indices) g.paged[i] = withIt[i + 1]
                    g.clockY = withIt[0]
                    g.hasClock = true
                }
            }
            g.itemH = items[0].height.toFloat()
            layout(w, h) {
                // Read here, not in measure: the glide only re-places the items.
                val p = state.presenceValue()
                fun x(width: Int) = Alignment.CenterHorizontally.align(width, w, layoutDirection)
                pill.place(x(pill.width), 0)
                clock?.place(x(clock.width), g.clockY)
                items.forEachIndexed { i, item ->
                    val y = g.itemY(i, p).roundToInt()
                    g.placed[i] = y
                    item.place(x(item.width), y)
                }
            }
        }
    }
}

/**
 * One rail target: 96 x 96 with a 46 px icon ([RailSpec]), pressable (`tap`, so it scales like every control). It draws its icon
 * twice, silver and dark, each clipped to where the pill is or isn't: [drawIcon] and [drawDarkIcon].
 */
@Composable
private fun RailItem(
    icon: ImageVector,
    label: String,
    modifier: Modifier,
    drawIcon: ContentDrawScope.() -> Unit,
    drawDarkIcon: ContentDrawScope.() -> Unit,
    onLongClick: (() -> Unit)?,
    onClick: () -> Unit,
) {
    val ink = LocalInk.current
    Box(
        modifier
            .semantics { contentDescription = label }
            .tap(onLongClick = onLongClick, onClick = onClick)
            .size(RailSpec.ITEM.px),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, RailSpec.ICON, ink.silver, Modifier.drawWithContent(drawIcon))
        Icon(icon, RailSpec.ICON, Tokens.OnMetal, Modifier.drawWithContent(drawDarkIcon))
    }
}

/**
 * The rail's motion state. The pill rides on the item it belongs to ([anchor]) plus a [delta] that springs to 0: a
 * change of item re-anchors it and turns the distance into delta, keeping its velocity, so a quick second tap or
 * knob slide glides on from wherever the pill is. [presence] is 0 on Home and 1 with the clock (the item layout);
 * [clockAlpha] is the clock's fade. Main thread only.
 */
@Stable
internal class RailMotion(
    initialIndex: Int,
    withClock: Boolean,
    private val delta: Animatable<Float, AnimationVector1D>,
    private val presence: Animatable<Float, AnimationVector1D>,
    private val clockAlpha: Animatable<Float, AnimationVector1D>,
) {
    /** The item the pill rides on; changed only by [glideTo], together with [delta]. */
    var anchor by mutableIntStateOf(initialIndex)
        private set

    /** The clock is out of the layout (on Home, once its fade-out has finished). */
    var clockGone by mutableStateOf(!withClock)
        private set

    val geometry = RailGeometry()

    fun presenceValue(): Float = presence.value

    /** The pill's top in the item column (px), as drawn now. */
    fun pillY(): Float = geometry.itemY(anchor, presence.value) + delta.value

    val pillYProvider: () -> Float = { pillY() }
    val clockAlphaProvider: () -> Float = { clockAlpha.value.coerceIn(0f, 1f) }

    /**
     * Follows [target] until cancelled. Each change starts its animation in a child and returns at once, so the next
     * change can read the running animation's velocity before it interrupts it (a cancelled Animatable forgets it).
     */
    suspend fun follow(target: () -> RailTarget, policy: () -> MotionPolicy) = coroutineScope {
        snapshotFlow { target() }.collect { t ->
            val motion = policy()
            val shown = if (t.withClock) 1f else 0f
            // Read before any snap: a snap (or a cancelled animation) forgets the speed.
            val velocity = delta.velocity
            val running = delta.isRunning
            var glide = false
            if (presence.targetValue != shown) {
                if (motion.mode == MotionMode.FULL) {
                    val v = presence.velocity
                    val r = presence.isRunning
                    launch { presence.glideTo(shown, motion.move(Springs.Snappy, Thresholds.PROGRESS), v, r) }
                } else {
                    // Moving or reduce motion: the items take their places at once. The pill glides on from where it
                    // was drawn: the jump of its item goes into its delta.
                    val before = pillY()
                    presence.snapTo(shown)
                    val jump = before - pillY()
                    if (jump != 0f) {
                        delta.snapTo(delta.value + jump)
                        glide = true
                    }
                }
            }
            if (t.index != anchor) {
                val from = pillY()
                anchor = t.index
                delta.snapTo(from - geometry.itemY(t.index, presence.value))
                glide = true
            }
            if (glide) launch { delta.glideTo(0f, motion.offset(Springs.Snappy), velocity, running) }
            if (clockAlpha.targetValue != shown) {
                if (t.withClock) clockGone = false
                val v = clockAlpha.velocity
                val r = clockAlpha.isRunning
                when {
                    // Parked the clock fades with the items' glide (the same snappy curve).
                    motion.mode == MotionMode.FULL -> launch {
                        clockAlpha.glideTo(shown, motion.move(Springs.Snappy, Thresholds.PROGRESS), v, r)
                        if (!t.withClock) clockGone = true
                    }
                    // Otherwise it fades in on its own, in the place the items have already made for it...
                    t.withClock -> launch { clockAlpha.glideTo(1f, motion.fade(Springs.Smooth), v, r) }
                    // ...and leaves at once, with its place (Home shows the big clock).
                    else -> {
                        clockAlpha.snapTo(0f)
                        clockGone = true
                    }
                }
            }
        }
    }

    /**
     * Draws item [index]'s icon, silver ([dark] false) or dark: each only where the pill doesn't (or does) cover it.
     * At rest that is the whole icon or nothing, drawn without a clip.
     */
    private fun iconDrawer(index: Int, dark: Boolean): ContentDrawScope.() -> Unit = {
        val icon = this
        // The icon is centred in its item; the pill is as tall as an item.
        val iconTop = geometry.placed[index] + (geometry.itemH - size.height) / 2f
        val top = pillY() - iconTop
        val bottom = top + geometry.itemH
        when {
            bottom <= 0f || top >= size.height -> if (!dark) drawContent()
            top <= 0f && bottom >= size.height -> if (dark) drawContent()
            else -> clipRect(0f, top, size.width, bottom, if (dark) ClipOp.Intersect else ClipOp.Difference) { icon.drawContent() }
        }
    }

    /** Built once: the icons' draw blocks never change, so a glide only redraws them. */
    val silverIcons = Array(Page.rail.size) { iconDrawer(it, dark = false) }
    val darkIcons = Array(Page.rail.size) { iconDrawer(it, dark = true) }
}

/** What the rail shows: the active item and whether the clock is up. */
internal data class RailTarget(val index: Int, val withClock: Boolean)

/** Where the rail items sit (px from the top of the item column), written by the layout, read when drawing. */
internal class RailGeometry {
    /** Item tops on Home (no clock). */
    val home = IntArray(Page.rail.size)

    /** Item tops on the other pages, under the clock. */
    val paged = IntArray(Page.rail.size)

    /** Item tops as last placed. */
    val placed = IntArray(Page.rail.size)
    var clockY = 0
    var hasClock = false
    var itemH = 0f

    /** Item [index]'s top for a clock presence [p] (0 = Home's layout, 1 = with the clock). */
    fun itemY(index: Int, p: Float): Float {
        val i = index.coerceIn(0, home.lastIndex)
        return if (!hasClock) home[i].toFloat() else home[i] + (paged[i] - home[i]) * p
    }
}

/** Test hook: the pill's top in the rail's item column, in px (read by the rail motion tests, never by the UI). */
internal val RailPillY = SemanticsPropertyKey<() -> Float>("RailPillY")

private const val PILL = "pill"
private const val CLOCK = "clock"
/**
 * Rail sizes in px (round 3, owner decision 2026-11-22; they were 80 / 34 / 26): the rail stays [Tokens.RAIL_W] wide,
 * the buttons are [ITEM] square with a [RADIUS] corner and [ICON] icons, centred ([SIDE_PAD] each side), with
 * [END_PAD] above the first and below the last and the rest spaced evenly between them.
 */
internal object RailSpec {
    const val ITEM = 96
    const val ICON = 46
    const val RADIUS = 30
    const val SIDE_PAD = (Tokens.RAIL_W - ITEM) / 2 // 8
    const val END_PAD = 36
}

internal fun railLabel(p: Page) = when (p) {
    Page.HOME -> "Home"
    Page.MEDIA -> "Media"
    Page.PHONE -> "Phone"
    Page.CAR -> "Car"
    else -> "Apps"
}

private fun railIcon(p: Page) = when (p) {
    Page.HOME -> Icons.Home
    Page.MEDIA -> Icons.Music
    Page.PHONE -> Icons.Phone
    Page.CAR -> Icons.Car
    else -> Icons.Apps
}
