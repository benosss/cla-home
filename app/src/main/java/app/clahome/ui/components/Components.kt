package app.clahome.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.MediaMotion
import app.clahome.ui.motion.pressFeedback
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Radius
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.bodyStyle
import app.clahome.ui.theme.px
import app.clahome.ui.theme.secondaryStyle
import app.clahome.ui.theme.tabularFigures

/**
 * A panel: console rgba(17,17,21,0.86), 1 px border, radius [Radius.PANEL], padding 32 (px). DESIGN-v3: a box only
 * for things that belong together. [border]/[borderWidth]/[surface] let a panel turn red or amber as one unit when
 * it needs attention (REQUIREMENTS A6).
 */
@Composable
fun ClaCard(
    modifier: Modifier = Modifier,
    padding: Int = 32,
    paddingTop: Int = padding,
    border: Color = Tokens.CardBorder,
    borderWidth: Int = 1,
    surface: Color = Tokens.Card,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(Radius.PANEL.px)
    Box(
        modifier
            .background(surface, shape)
            .border(borderWidth.px, border, shape)
            .padding(PaddingValues(start = padding.px, end = padding.px, top = paddingTop.px, bottom = padding.px)),
        content = content,
    )
}

/**
 * Click without ripple (there's no Material theme). [onLongClick], when set, fires on a long press instead of
 * [onClick]. The action runs at once; nothing waits for an animation (REQUIREMENTS L2).
 *
 * Press feedback is built in ([pressFeedback], docs/MOTION.md "Any press"): everything AFTER `tap` in the modifier
 * chain scales to 0.96 (0.98 over 200 px) on finger-down and springs back on release. So put `tap` before the
 * element's size, background, border and focus ring, and after its position (offset, weight). The hit area is the
 * element's own and never shrinks while pressed. [pressFeedback] = false for backdrops, touch swallowers and other
 * full-area targets, which must never scale (the dim behind the call card).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.tap(enabled: Boolean = true, onLongClick: (() -> Unit)? = null, pressFeedback: Boolean = true, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return combinedClickable(
        interactionSource = source,
        indication = null,
        enabled = enabled,
        role = Role.Button,
        onLongClick = onLongClick,
        onClick = onClick,
    ).then(if (pressFeedback) Modifier.pressFeedback(source) else Modifier)
}

/**
 * Knob focus (REQUIREMENTS F4): a 4 px silver ring 6 px outside the element plus a faint white wash over it, so the
 * selection reads at a glance from arm's length. [radius] is the element's own corner radius in px (the ring follows
 * it, 6 px larger); for a circle pass half its size.
 */
@Composable
fun Modifier.focusRing(focused: Boolean, radius: Int): Modifier {
    if (!focused) return this
    val color = LocalInk.current.silver
    return drawWithContent {
        drawContent()
        drawRoundRect(color = Color.White.copy(alpha = 0.09f), cornerRadius = CornerRadius(radius.toFloat()))
        drawRoundRect(
            color = color,
            topLeft = Offset(-FOCUS_GAP, -FOCUS_GAP),
            size = Size(size.width + 2 * FOCUS_GAP, size.height + 2 * FOCUS_GAP),
            cornerRadius = CornerRadius(radius + FOCUS_GAP),
            style = Stroke(width = FOCUS_STROKE),
        )
    }
}

/** The focus ring sits this many px outside the element... */
internal const val FOCUS_GAP = 6f

/** ...and is this many px wide. */
internal const val FOCUS_STROKE = 4f

/**
 * A square icon button inside a panel with [Radius.CONTROL] corners, or a circle ([round]) in the transport row.
 * [selected] (shuffle or repeat on) brightens the surface and the icon; it is never metal (DESIGN-v3: metal only on
 * play and the active rail item).
 */
@Composable
fun IconTile(
    icon: ImageVector,
    size: Int,
    iconSize: Int,
    round: Boolean = false,
    selected: Boolean = false,
    background: Color = Color.Transparent,
    tint: Color = LocalInk.current.silver,
    focused: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val shape = if (round) CircleShape else RoundedCornerShape(Radius.CONTROL.px)
    val ink = LocalInk.current
    Box(
        modifier
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)
            .then(if (onClick != null) Modifier.tap(enabled, onClick = onClick) else Modifier)
            .focusRing(focused, if (round) size / 2 else Radius.CONTROL)
            .size(size.px)
            .background(if (selected) Tokens.Selected else background, shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, iconSize, (if (selected) ink.primary else tint).copy(alpha = if (enabled) 1f else 0.4f))
    }
}

/**
 * A rail item: 80x80, icon 34. The active one is the metal pill with a dark icon, one of the only two metal things
 * on screen (DESIGN-v3 "Metal means press here").
 */
@Composable
fun RailItem(
    icon: ImageVector,
    active: Boolean,
    contentDescription: String,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val ink = LocalInk.current
    val shape = RoundedCornerShape(Radius.CONTROL.px)
    Box(
        Modifier
            .semantics { this.contentDescription = contentDescription }
            .tap(onLongClick = onLongClick, onClick = onClick)
            .size(80.px)
            .then(if (active) Modifier.background(ink.metal, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, 34, if (active) Tokens.OnMetal else ink.silver)
    }
}

/** The metal play/pause circle: the music card's one bold control (DESIGN-v3 principle 1). */
@Composable
fun MetalCircle(size: Int, icon: ImageVector, iconSize: Int, focused: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier
            .tap(onClick = onClick)
            .focusRing(focused, size / 2)
            .size(size.px)
            .background(LocalInk.current.metal, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, iconSize, Tokens.OnMetal)
    }
}

/**
 * An outline icon button: no fill, a 2 px ring, [Radius.CONTROL]. For a secondary action that sits next to content
 * (the heart on Media), so it reads as pressable without competing with the metal play button.
 */
@Composable
fun OutlineIconButton(
    icon: ImageVector,
    size: Int,
    iconSize: Int,
    tint: Color,
    contentDescription: String,
    focused: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(Radius.CONTROL.px)
    Box(
        Modifier
            .semantics { this.contentDescription = contentDescription }
            .tap(onClick = onClick)
            .focusRing(focused, Radius.CONTROL)
            .size(size.px)
            .border(2.px, Tokens.Outline, shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, iconSize, tint)
    }
}

/**
 * A text button inside a panel: the control surface, [Radius.CONTROL], at least 80 px tall (A8), an optional icon
 * and a body-bold label. Disabled (a lockout) greys the icon and the label.
 */
@Composable
fun ControlButton(
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    height: Int = 80,
    focused: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val ink = LocalInk.current
    Row(
        modifier
            .tap(enabled, onClick = onClick)
            .focusRing(focused, Radius.CONTROL)
            .height(height.px)
            .background(Tokens.Button, RoundedCornerShape(Radius.CONTROL.px))
            .padding(horizontal = 24.px),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, 30, if (enabled) ink.silver else ink.silver.copy(alpha = 0.4f))
            Spacer(Modifier.width(12.px))
        }
        BasicText(label, style = bodyStyle(bold = true, color = if (enabled) ink.primary else Tokens.Sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * One option of a set (a segmented control): the chosen one has the brighter surface and a bold white label, the
 * others the plain surface and a regular silver label. Two cues, neither of them hue and none of them metal.
 */
@Composable
fun SegmentButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    focused: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val ink = LocalInk.current
    Box(
        modifier
            .semantics { this.selected = selected }
            .tap(enabled, onClick = onClick)
            .focusRing(focused, Radius.CONTROL)
            .height(80.px)
            .background(if (selected) Tokens.Selected else Tokens.Button, RoundedCornerShape(Radius.CONTROL.px))
            .padding(horizontal = 16.px),
        contentAlignment = Alignment.Center,
    ) {
        val color = when {
            !enabled -> Tokens.Sub
            selected -> ink.primary
            else -> ink.silver
        }
        BasicText(label, style = bodyStyle(bold = selected, color = color), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A status chip (the car card's state): the only full pill in the UI ([Radius.PILL]). */
@Composable
fun StatusPill(label: String, color: Color) {
    Box(
        Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(Radius.PILL.px))
            .padding(horizontal = 16.px, vertical = 6.px),
    ) {
        BasicText(label, style = secondaryStyle(color = color, bold = true), maxLines = 1)
    }
}

/**
 * Text whose digits keep one width ([tabularFigures]), for values that change while you look: clocks, timers,
 * speeds, distances, trip values. Reads exactly like [BasicText] to tests and accessibility.
 */
@Composable
fun Figures(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val figures = remember(text, style) { tabularFigures(text, style) }
    BasicText(figures, modifier, style, maxLines = maxLines, overflow = overflow)
}

private val BAR_HEIGHTS = floatArrayOf(6f, 10f, 14f, 18f)

/** 4 signal bars, 4 px wide, 6/10/14/18 tall. */
@Composable
fun SignalBars(bars: Int, color: Color, modifier: Modifier = Modifier) {
    Box(
        // Inside draw scopes 1 design px = 1 physical px.
        modifier.size(22.px, 18.px).drawBehind {
            val bw = 4f
            val gap = 2f
            for (i in BAR_HEIGHTS.indices) {
                val h = BAR_HEIGHTS[i]
                drawRoundRect(
                    color = if (i < bars) color else color.copy(alpha = 0.25f),
                    topLeft = Offset(i * (bw + gap), size.height - h),
                    size = Size(bw, h),
                    cornerRadius = CornerRadius(1f),
                )
            }
        },
    )
}

/**
 * Visualiser bars. [levels] is read only while drawing, so a new frame of audio levels redraws this
 * canvas without recomposing anything. The bars live in their own graphics layer so a frame re-records
 * only them, not the card around them.
 */
@Composable
fun VisualizerBars(
    levels: State<FloatArray>,
    bars: Int,
    barWidth: Int,
    maxHeight: Int,
    energy: State<Float>,
    c1: State<Color>,
    c2: State<Color>,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier.fillMaxWidth().height(maxHeight.px).graphicsLayer().drawWithCache {
            // The gradient is rebuilt only when the song colours change; each frame just reads the levels.
            val maxH = size.height
            val brush = Brush.verticalGradient(listOf(c1.value, c2.value), startY = 0f, endY = maxH)
            val bw = barWidth.toFloat()
            val gap = if (bars > 1) (size.width - bars * bw) / (bars - 1) else 0f
            val radius = CornerRadius(bw / 2)
            onDrawBehind {
                val l = levels.value
                if (l.isEmpty()) return@onDrawBehind
                val e = energy.value
                for (i in 0 until bars) {
                    val h = maxH * barFraction(l, i, bars, e)
                    drawRoundRect(brush = brush, topLeft = Offset(i * (bw + gap), maxH - h), size = Size(bw, h), cornerRadius = radius, alpha = 0.9f)
                }
            }
        },
    )
}

/**
 * Height fraction of bar [i] of [bars]: the loudest band in its slice of [levels], scaled by the speed
 * [energy] (DESIGN: `energy = 0.45 + 0.55·min(1, v/100)`), never below a 8 % floor so silence still shows a row.
 */
internal fun barFraction(levels: FloatArray, i: Int, bars: Int, energy: Float): Float {
    if (levels.isEmpty() || bars <= 0) return 0.08f
    val from = i * levels.size / bars
    val to = ((i + 1) * levels.size / bars).coerceAtLeast(from + 1).coerceAtMost(levels.size)
    var v = 0f
    for (k in from until to) v = maxOf(v, levels[k])
    return 0.08f + 0.92f * (v * energy).coerceIn(0f, 1f)
}

/** DESIGN: visualiser energy scales with speed, `0.45 + 0.55·min(1, v/100)`. */
internal fun visualizerEnergy(speedKmh: Int): Float = MediaMotion.visualizerEnergy(speedKmh.toFloat())

/** 4 px progress track; [fraction] is read at draw time (in its own layer). Optional seek thumb. */
@Composable
fun ProgressBar(fraction: () -> Float, color: Color, thumb: Int = 0, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().height(maxOf(4, thumb).px).graphicsLayer().drawBehind {
            val track = 4f
            val y = (size.height - track) / 2
            val f = fraction().coerceIn(0f, 1f)
            drawRoundRect(Color(0x29FFFFFF), Offset(0f, y), Size(size.width, track), CornerRadius(track / 2))
            drawRoundRect(color, Offset(0f, y), Size(size.width * f, track), CornerRadius(track / 2))
            if (thumb > 0) drawCircle(color, radius = thumb.toFloat() / 2, center = Offset(size.width * f, size.height / 2))
        },
    )
}
