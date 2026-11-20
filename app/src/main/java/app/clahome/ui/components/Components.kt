package app.clahome.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.semantics
import app.clahome.core.MediaMotion
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px

/**
 * The standard card: rgba(17,17,21,0.86), 1 px border, radius 28, padding 32 (px).
 * [border]/[borderWidth]/[surface] let a card turn red or amber when it needs attention (REQUIREMENTS A6).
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
    val shape = RoundedCornerShape(28.px)
    Box(
        modifier
            .background(surface, shape)
            .border(borderWidth.px, border, shape)
            .padding(PaddingValues(start = padding.px, end = padding.px, top = paddingTop.px, bottom = padding.px)),
        content = content,
    )
}

@Composable
fun Divider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.px).background(Color(0x1AFFFFFF)))
}

/**
 * Click without ripple (there's no Material theme; feedback is the knob focus ring and state change).
 * [onLongClick], when set, fires on a long press instead of [onClick].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.tap(enabled: Boolean = true, onLongClick: (() -> Unit)? = null, onClick: () -> Unit): Modifier =
    combinedClickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        enabled = enabled,
        role = Role.Button,
        onLongClick = onLongClick,
        onClick = onClick,
    )

/**
 * Knob focus (REQUIREMENTS F4): a 4 px silver ring 6 px outside the element plus a faint white wash over it, so the
 * selection reads at a glance from arm's length.
 */
@Composable
fun Modifier.focusRing(focused: Boolean, radius: Int): Modifier {
    if (!focused) return this
    val color = LocalInk.current.silver
    return drawWithContent {
        drawContent()
        drawRoundRect(color = Color.White.copy(alpha = 0.09f), cornerRadius = CornerRadius(radius.toFloat()))
        val inset = -6f
        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(size.width - 2 * inset, size.height - 2 * inset),
            cornerRadius = CornerRadius((radius + 6).toFloat()),
            style = Stroke(width = 4f),
        )
    }
}

/** A square icon button; metal when [active]. */
@Composable
fun IconTile(
    icon: ImageVector,
    size: Int,
    iconSize: Int,
    radius: Int,
    active: Boolean = false,
    background: Color = Color.Transparent,
    tint: Color = LocalInk.current.silver,
    focused: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(radius.px)
    val ink = LocalInk.current
    Box(
        modifier
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)
            .focusRing(focused, radius)
            .size(size.px)
            .then(if (active) Modifier.background(ink.metal, shape) else Modifier.background(background, shape))
            .then(if (onClick != null) Modifier.tap(enabled, onLongClick, onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, iconSize, if (active) Tokens.OnMetal else tint.copy(alpha = if (enabled) 1f else 0.4f))
    }
}

/** The metal play/pause circle. */
@Composable
fun MetalCircle(size: Int, icon: ImageVector, iconSize: Int, focused: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier
            .focusRing(focused, size / 2)
            .size(size.px)
            .background(LocalInk.current.metal, CircleShape)
            .tap(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, iconSize, Tokens.OnMetal)
    }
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
