package app.clahome.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import app.clahome.core.Doors
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px

/** The standard card: rgba(17,17,21,0.86), 1 px border, radius 28, padding 32 (px). */
@Composable
fun ClaCard(
    modifier: Modifier = Modifier,
    padding: Int = 32,
    paddingTop: Int = padding,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(28.px)
    Box(
        modifier
            .background(Tokens.Card, shape)
            .border(1.px, Tokens.CardBorder, shape)
            .padding(PaddingValues(start = padding.px, end = padding.px, top = paddingTop.px, bottom = padding.px)),
        content = content,
    )
}

@Composable
fun Divider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.px).background(Color(0x1AFFFFFF)))
}

/** Click without ripple (there's no Material theme; feedback is the knob focus ring and state change). */
@Composable
fun Modifier.tap(enabled: Boolean = true, onClick: () -> Unit): Modifier =
    clickable(remember { MutableInteractionSource() }, indication = null, enabled = enabled, onClick = onClick)

/** Knob focus: a 3 px silver ring drawn outside the element when focused. */
@Composable
fun Modifier.focusRing(focused: Boolean, radius: Int): Modifier {
    if (!focused) return this
    val color = LocalInk.current.silver
    return drawBehind {
        val inset = -6f
        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(size.width - 2 * inset, size.height - 2 * inset),
            cornerRadius = CornerRadius((radius + 6).toFloat()),
            style = Stroke(width = 3f),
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
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(radius.px)
    Box(
        Modifier
            .focusRing(focused, radius)
            .size(size.px)
            .then(if (active) Modifier.background(Tokens.Metal, shape) else Modifier.background(background, shape))
            .then(if (onClick != null) Modifier.tap(enabled, onClick) else Modifier),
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
            .background(Tokens.Metal, CircleShape)
            .tap(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, iconSize, Tokens.OnMetal)
    }
}

/** 4 signal bars, 4 px wide, 6/10/14/18 tall. */
@Composable
fun SignalBars(bars: Int, color: Color, modifier: Modifier = Modifier) {
    Box(
        // Inside draw scopes 1 design px = 1 physical px.
        modifier.size(22.px, 18.px).drawBehind {
            val bw = 4f
            val gap = 2f
            listOf(6, 10, 14, 18).forEachIndexed { i, hPx ->
                val h = hPx.toFloat()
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
 * Top-down car outline, front at the top. Doors, boot and bonnet light up red when open (doors swing out).
 * RHD: the front RIGHT door is the driver's.
 */
@Composable
fun CarOutline(doors: Doors, width: Dp, height: Dp, modifier: Modifier = Modifier) {
    val ink = LocalInk.current.silver
    val red = Tokens.Critical
    Box(
        modifier.size(width, height).drawBehind {
            val w = size.width
            val h = size.height
            val s = (w / 30f).coerceAtLeast(2f)
            val line = ink.copy(alpha = 0.55f)
            val glass = ink.copy(alpha = 0.28f)
            // Body: rounded nose and tail.
            drawRoundRect(line, Offset(s / 2, s / 2), Size(w - s, h - s), CornerRadius(w * 0.36f, w * 0.5f), style = Stroke(s))
            // Bonnet (front) and boot (rear) panels.
            if (doors.bonnet) {
                drawRoundRect(red, Offset(w * 0.12f, h * 0.035f), Size(w * 0.76f, h * 0.2f), CornerRadius(w * 0.3f, w * 0.3f))
            } else {
                drawLine(line, Offset(w * 0.18f, h * 0.24f), Offset(w * 0.82f, h * 0.24f), s * 0.7f)
            }
            if (doors.boot) {
                drawRoundRect(red, Offset(w * 0.14f, h * 0.83f), Size(w * 0.72f, h * 0.135f), CornerRadius(w * 0.26f, w * 0.26f))
            } else {
                drawLine(line, Offset(w * 0.2f, h * 0.84f), Offset(w * 0.8f, h * 0.84f), s * 0.7f)
            }
            // Windscreen, roof, rear window.
            val windscreen = Path().apply {
                moveTo(w * 0.2f, h * 0.27f); lineTo(w * 0.8f, h * 0.27f); lineTo(w * 0.86f, h * 0.38f); lineTo(w * 0.14f, h * 0.38f); close()
            }
            drawPath(windscreen, glass)
            drawRoundRect(ink.copy(alpha = 0.12f), Offset(w * 0.16f, h * 0.4f), Size(w * 0.68f, h * 0.26f), CornerRadius(w * 0.08f))
            val rear = Path().apply {
                moveTo(w * 0.16f, h * 0.68f); lineTo(w * 0.84f, h * 0.68f); lineTo(w * 0.76f, h * 0.76f); lineTo(w * 0.24f, h * 0.76f); close()
            }
            drawPath(rear, glass)
            // Mirrors.
            drawLine(line, Offset(0f, h * 0.33f), Offset(-w * 0.08f, h * 0.31f), s, StrokeCap.Round)
            drawLine(line, Offset(w, h * 0.33f), Offset(w * 1.08f, h * 0.31f), s, StrokeCap.Round)
            // Doors: front 0.36-0.53, rear 0.54-0.70 of the length.
            fun door(left: Boolean, top: Float, bottom: Float, open: Boolean) {
                val x = if (left) s / 2 else w - s / 2
                val y0 = h * top
                val len = h * (bottom - top)
                if (open) {
                    val dx = (if (left) -1 else 1) * len * 0.5f
                    drawLine(red, Offset(x, y0), Offset(x + dx, y0 + len * 0.85f), s * 1.8f, StrokeCap.Round)
                } else {
                    drawLine(ink.copy(alpha = 0.8f), Offset(x, y0 + s), Offset(x, y0 + len - s), s * 1.3f, StrokeCap.Round)
                }
            }
            door(left = true, top = 0.36f, bottom = 0.53f, open = doors.frontLeft)
            door(left = false, top = 0.36f, bottom = 0.53f, open = doors.frontRight)
            door(left = true, top = 0.54f, bottom = 0.70f, open = doors.rearLeft)
            door(left = false, top = 0.54f, bottom = 0.70f, open = doors.rearRight)
        },
    )
}

/**
 * Visualiser bars. [levels] is read only while drawing, so a new frame of audio levels redraws this
 * canvas without recomposing anything.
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
        modifier.fillMaxWidth().height(maxHeight.px).drawWithCache {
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
                    // Downsample bands → bars by taking the loudest band in each slice.
                    val from = i * l.size / bars
                    val to = ((i + 1) * l.size / bars).coerceAtLeast(from + 1)
                    var v = 0f
                    for (k in from until to) v = maxOf(v, l[k])
                    val h = (maxH * (0.08f + 0.92f * (v * e).coerceIn(0f, 1f))).coerceAtLeast(bw * 0.5f)
                    drawRoundRect(brush = brush, topLeft = Offset(i * (bw + gap), maxH - h), size = Size(bw, h), cornerRadius = radius, alpha = 0.9f)
                }
            }
        },
    )
}

/** 4 px progress track; [fraction] is read at draw time. Optional seek thumb. */
@Composable
fun ProgressBar(fraction: () -> Float, color: Color, thumb: Int = 0, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().height(maxOf(4, thumb).px).drawBehind {
            val track = 4f
            val y = (size.height - track) / 2
            val f = fraction().coerceIn(0f, 1f)
            drawRoundRect(Color(0x29FFFFFF), Offset(0f, y), Size(size.width, track), CornerRadius(track / 2))
            drawRoundRect(color, Offset(0f, y), Size(size.width * f, track), CornerRadius(track / 2))
            if (thumb > 0) drawCircle(color, radius = thumb.toFloat() / 2, center = Offset(size.width * f, size.height / 2))
        },
    )
}
