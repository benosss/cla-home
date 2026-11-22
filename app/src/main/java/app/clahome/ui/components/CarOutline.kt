package app.clahome.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import app.clahome.core.Doors
import app.clahome.core.Radar
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens

/**
 * Top-down car, front at the top, drawn as a car rather than a rounded rectangle: four wheels standing proud of
 * the body, wing mirrors, a tapered nose and tail, bonnet, windscreen, roof, rear window and boot lid.
 *
 * Open panels light up in [openColor] (red by default; amber on the Home car card): the bonnet and boot lid fill,
 * and an open door swings out from its front hinge, as far as [doorSwing] of its length sideways. RHD: the front RIGHT door is the driver's (REQUIREMENTS B3). [radar], when given, draws the
 * parking-sensor arcs in front of and behind the car (B16); they extend outside the composable's bounds,
 * so leave about 40 px of room above and below on the Car page.
 */
@Composable
fun CarOutline(
    doors: Doors,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
    radar: Radar? = null,
    openColor: Color = Tokens.Critical,
    doorSwing: Float = DEFAULT_DOOR_SWING,
) {
    val ink = LocalInk.current
    val silver = ink.silver
    Box(
        modifier.size(width, height).drawWithCache {
            val w = size.width
            val h = size.height
            fun p(x: Float, y: Float) = Offset(x * w, y * h)
            val body = Path().apply {
                moveTo(0.50f * w, 0.010f * h)
                cubicTo(0.70f * w, 0.010f * h, 0.86f * w, 0.022f * h, 0.92f * w, 0.075f * h)
                cubicTo(0.965f * w, 0.115f * h, 0.975f * w, 0.16f * h, 0.975f * w, 0.22f * h)
                lineTo(0.975f * w, 0.82f * h)
                cubicTo(0.975f * w, 0.90f * h, 0.955f * w, 0.95f * h, 0.89f * w, 0.972f * h)
                cubicTo(0.78f * w, 0.992f * h, 0.62f * w, 0.995f * h, 0.50f * w, 0.995f * h)
                cubicTo(0.38f * w, 0.995f * h, 0.22f * w, 0.992f * h, 0.11f * w, 0.972f * h)
                cubicTo(0.045f * w, 0.95f * h, 0.025f * w, 0.90f * h, 0.025f * w, 0.82f * h)
                lineTo(0.025f * w, 0.22f * h)
                cubicTo(0.025f * w, 0.16f * h, 0.035f * w, 0.115f * h, 0.08f * w, 0.075f * h)
                cubicTo(0.14f * w, 0.022f * h, 0.30f * w, 0.010f * h, 0.50f * w, 0.010f * h)
                close()
            }
            val bonnet = Path().apply {
                moveTo(0.12f * w, 0.295f * h)
                lineTo(0.88f * w, 0.295f * h)
                lineTo(0.925f * w, 0.11f * h)
                cubicTo(0.84f * w, 0.035f * h, 0.66f * w, 0.03f * h, 0.50f * w, 0.03f * h)
                cubicTo(0.34f * w, 0.03f * h, 0.16f * w, 0.035f * h, 0.075f * w, 0.11f * h)
                close()
            }
            val windscreen = Path().apply {
                moveTo(0.19f * w, 0.315f * h)
                quadraticTo(0.50f * w, 0.300f * h, 0.81f * w, 0.315f * h)
                lineTo(0.875f * w, 0.430f * h)
                lineTo(0.125f * w, 0.430f * h)
                close()
            }
            val rearWindow = Path().apply {
                moveTo(0.125f * w, 0.700f * h)
                lineTo(0.875f * w, 0.700f * h)
                lineTo(0.80f * w, 0.785f * h)
                quadraticTo(0.50f * w, 0.795f * h, 0.20f * w, 0.785f * h)
                close()
            }
            val boot = Path().apply {
                moveTo(0.16f * w, 0.805f * h)
                lineTo(0.84f * w, 0.805f * h)
                lineTo(0.935f * w, 0.90f * h)
                cubicTo(0.90f * w, 0.965f * h, 0.70f * w, 0.978f * h, 0.50f * w, 0.978f * h)
                cubicTo(0.30f * w, 0.978f * h, 0.10f * w, 0.965f * h, 0.065f * w, 0.90f * h)
                close()
            }
            fun mirror(left: Boolean) = Path().apply {
                val sx = if (left) 0.025f else 0.975f
                val dir = if (left) -1f else 1f
                moveTo(sx * w, 0.318f * h)
                lineTo((sx + dir * 0.13f) * w, 0.333f * h)
                lineTo((sx + dir * 0.11f) * w, 0.362f * h)
                lineTo(sx * w, 0.356f * h)
                close()
            }
            val mirrors = listOf(mirror(true), mirror(false))
            val s = (w / 46f).coerceAtLeast(1.5f) // outline stroke
            val outline = Stroke(width = s, join = StrokeJoin.Round)
            val bodyFill = Color(0xFF17171C)
            val line = silver.copy(alpha = 0.75f)
            val faint = silver.copy(alpha = 0.32f)
            val glass = silver.copy(alpha = 0.30f)
            val wheel = silver.copy(alpha = 0.55f)
            val red = openColor
            // Doors: front 0.33-0.53, rear 0.53-0.70 of the length.
            val doorSpans = floatArrayOf(0.33f, 0.53f, 0.70f)

            onDrawBehind {
                radar?.let { drawRadar(it, w, h) }
                // Wheels first, so the body covers their inner halves and the tyres stand proud of the sides.
                val ww = 0.14f * w
                val wh = 0.15f * h
                for (y in floatArrayOf(0.125f, 0.725f)) {
                    drawRoundRect(wheel, p(-0.045f, y), Size(ww, wh), CornerRadius(ww * 0.35f))
                    drawRoundRect(wheel, p(1.045f, y) - Offset(ww, 0f), Size(ww, wh), CornerRadius(ww * 0.35f))
                }
                for (m in mirrors) drawPath(m, line)
                drawPath(body, bodyFill)
                // Bonnet and boot lid: filled when open, otherwise just their shut lines and creases.
                if (doors.bonnet) {
                    drawPath(bonnet, red.copy(alpha = 0.9f))
                } else {
                    drawLine(faint, p(0.30f, 0.06f), p(0.34f, 0.28f), s * 0.8f, StrokeCap.Round)
                    drawLine(faint, p(0.70f, 0.06f), p(0.66f, 0.28f), s * 0.8f, StrokeCap.Round)
                }
                if (doors.boot) {
                    drawPath(boot, red.copy(alpha = 0.9f))
                } else {
                    drawLine(faint, p(0.17f, 0.805f), p(0.83f, 0.805f), s * 0.8f, StrokeCap.Round)
                }
                drawPath(windscreen, glass)
                drawRoundRect(silver.copy(alpha = 0.10f), p(0.15f, 0.445f), Size(0.70f * w, 0.24f * h), CornerRadius(0.10f * w))
                drawRoundRect(faint, p(0.15f, 0.445f), Size(0.70f * w, 0.24f * h), CornerRadius(0.10f * w), style = Stroke(s * 0.7f))
                drawPath(rearWindow, glass)
                // Head- and tail-light strips at the corners.
                drawLine(line, p(0.11f, 0.068f), p(0.27f, 0.034f), s * 1.6f, StrokeCap.Round)
                drawLine(line, p(0.89f, 0.068f), p(0.73f, 0.034f), s * 1.6f, StrokeCap.Round)
                drawLine(faint, p(0.12f, 0.958f), p(0.27f, 0.978f), s * 1.6f, StrokeCap.Round)
                drawLine(faint, p(0.88f, 0.958f), p(0.73f, 0.978f), s * 1.6f, StrokeCap.Round)
                drawPath(body, line, style = outline)
                // Door seams on both sides; open doors swing out from their front hinge.
                drawDoor(left = true, doorSpans[0], doorSpans[1], doors.frontLeft, w, h, s, faint, red, doorSwing)
                drawDoor(left = false, doorSpans[0], doorSpans[1], doors.frontRight, w, h, s, faint, red, doorSwing)
                drawDoor(left = true, doorSpans[1], doorSpans[2], doors.rearLeft, w, h, s, faint, red, doorSwing)
                drawDoor(left = false, doorSpans[1], doorSpans[2], doors.rearRight, w, h, s, faint, red, doorSwing)
            }
        },
    )
}

/** How far an open door swings out sideways, as a fraction of its length (about 35 degrees). */
internal const val DEFAULT_DOOR_SWING = 0.57f

private fun DrawScope.drawDoor(left: Boolean, top: Float, bottom: Float, open: Boolean, w: Float, h: Float, s: Float, seam: Color, red: Color, swing: Float) {
    val edge = if (left) 0.025f * w else 0.975f * w
    val inner = if (left) 0.13f * w else 0.87f * w
    val y0 = top * h
    val y1 = bottom * h
    if (open) {
        // The door opening along the side, and the door itself swung out ~35 degrees from its hinge.
        val dir = if (left) -1f else 1f
        val len = y1 - y0
        drawLine(red, Offset(edge, y0), Offset(edge, y1), s * 2f, StrokeCap.Round)
        drawLine(red, Offset(edge, y0), Offset(edge + dir * len * swing, y0 + len * 0.82f), s * 2.2f, StrokeCap.Round)
    } else {
        drawLine(seam, Offset(edge, y0), Offset(inner, y0), s * 0.8f, StrokeCap.Round)
        drawLine(seam, Offset(edge, y1), Offset(inner, y1), s * 0.8f, StrokeCap.Round)
        // Door handle.
        val hy = y0 + (y1 - y0) * 0.30f
        val hx = if (left) edge + 0.035f * w else edge - 0.035f * w
        drawLine(seam, Offset(hx, hy), Offset(hx, hy + (y1 - y0) * 0.16f), s, StrokeCap.Round)
    }
}

/** Parking-sensor level → colour (status colours only): null when the sensor sees nothing. */
internal fun radarColor(level: Int): Color? = when {
    level >= RADAR_NONE -> null
    level <= 2 -> Tokens.Critical
    level <= 4 -> Tokens.Warning
    else -> Tokens.Ok
}

/** The stock driver treats a level of 7 or more as "nothing there" (CarRadarInfo.iHide). 0 is closest. */
internal const val RADAR_NONE = 7

internal fun Radar.frontLevels() = intArrayOf(frontLeft, frontLeftMid, frontRightMid, frontRight)

internal fun Radar.rearLevels() = intArrayOf(rearLeft, rearLeftMid, rearRightMid, rearRight)

/** True when any parking sensor reports an obstacle. */
internal fun Radar.anyObstacle(): Boolean = (frontLevels() + rearLevels()).any { it < RADAR_NONE }

/**
 * Four arcs in front of the nose and four behind the tail, one per sensor (left to right as seen from above).
 * A closer obstacle draws its arc nearer the car and in a stronger status colour.
 */
private fun DrawScope.drawRadar(radar: Radar, w: Float, h: Float) {
    val unit = w / 172f
    val stroke = Stroke(width = 8f * unit, cap = StrokeCap.Round)
    fun arcs(levels: IntArray, cy: Float, front: Boolean) {
        for (i in 0 until 4) {
            val color = radarColor(levels[i]) ?: continue
            val d = (8f + levels[i] * 5f) * unit
            val rx = 0.50f * w + d
            val ry = 0.20f * h + d
            // Screen angles grow clockwise and 270 is straight up. Front sensors run left→right across the
            // top (200..340); rear ones left→right across the bottom (160 down to 20).
            val start = if (front) 200f + i * 35f + 2f else 160f - (i + 1) * 35f + 2f
            drawArc(color, start, 31f, useCenter = false, topLeft = Offset(w / 2 - rx, cy - ry), size = Size(2 * rx, 2 * ry), style = stroke)
        }
    }
    arcs(radar.frontLevels(), 0.21f * h, front = true)
    arcs(radar.rearLevels(), 0.79f * h, front = false)
}
