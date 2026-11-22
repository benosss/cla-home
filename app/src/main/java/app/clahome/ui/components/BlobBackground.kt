package app.clahome.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.clahome.core.MediaColors
import app.clahome.core.MediaMotion
import app.clahome.ui.motion.GLOW_COLOR_MS
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.theme.LocalAnimate
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Blob motion and glow (docs/DESIGN.md "Background"). Pure, unit-tested. The formulas live in [MediaMotion] (core),
 * so the media area's colour clamp and the UI use the same numbers.
 */
object BlobMotion {
    /** REQUIREMENTS A3: the glow is at most 55 % opacity (0.42 parked, 0.55 from 126 km/h; owner pick 2026-11-22). */
    const val GLOW_MAX = MediaMotion.MAX_GLOW

    /** REQUIREMENTS A11 / DESIGN: at night (low beam) the glow is 0.75 × day, so at most about 41 %. */
    const val NIGHT_GLOW_MAX = MediaMotion.NIGHT_GLOW

    /** dp/dt = 0.375 × (1 + v/30) per second (the mock's 0.045 per 120 ms). */
    fun phaseRate(speedKmh: Int): Float = MediaMotion.phaseRatePerSec(speedKmh.toFloat())

    fun amplitude(speedKmh: Int): Float = MediaMotion.amplitude(speedKmh.toFloat())

    /**
     * Blob 1 opacity. DESIGN's curve `min(0.6, 0.42 + v/700)` keeps its shape (livelier with speed, A4) but is
     * rescaled to REQUIREMENTS A3: 0.42 parked, 0.55 from 126 km/h (owner pick 2026-11-22). Night is 0.75 × day
     * (0.315 parked, about 0.41 at most).
     */
    fun glow(speedKmh: Int, night: Boolean): Float = MediaMotion.glowAlpha(speedKmh.toFloat(), night)

    /** Offsets in px for the three blobs at phase [p], written as x0,y0,x1,y1,x2,y2 into [out] (no per-frame allocation). */
    fun offsets(p: Float, amp: Float, out: FloatArray) {
        out[0] = sin(p) * 240f * amp
        out[1] = cos(0.78f * p) * 130f * amp
        out[2] = cos(0.9f * p) * 280f * amp
        out[3] = sin(1.1f * p) * 150f * amp
        out[4] = sin(0.66f * p + 1f) * 200f * amp
        out[5] = cos(p) * 110f * amp
    }
}

/**
 * The drifting song-coloured glow behind the cards. API 28 has no RenderEffect blur, so each blob is one tiny
 * pre-rendered radial-gradient alpha mask (64 px) scaled up with bilinear filtering and tinted at draw time.
 * Per frame that is three textured quads: the phase lives in a float state read only while drawing, so the
 * animation never recomposes, and the loop runs only while the activity is started.
 */
@Composable
fun BlobBackground(colors: MediaColors, speedKmh: State<Int>, night: Boolean, active: Boolean) {
    // Read only inside draw: the 1.5 s crossfade redraws without recomposing. The glow colours, not the card tint
    // (the card lands first in 900 ms, the room follows: docs/MOTION.md "Colour").
    val motion = LocalMotion.current
    val c1 = animateColorAsState(colors.glow1, motion.colorSpec(GLOW_COLOR_MS), label = "c1")
    val c2 = animateColorAsState(colors.glow2, motion.colorSpec(GLOW_COLOR_MS), label = "c2")
    val mask = remember { blobMask(MASK_PX) }
    val phase = remember { mutableFloatStateOf(0f) }
    val animate = LocalAnimate.current && active
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val awake = rememberWakeFade(active)

    if (animate) {
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var last = -1L
                while (true) {
                    withFrameNanos { t ->
                        if (last >= 0) phase.floatValue += (t - last) / 1e9f * BlobMotion.phaseRate(speedKmh.value)
                        last = t
                    }
                }
            }
        }
    }

    val offsets = remember { FloatArray(6) }
    Box(
        Modifier
            .fillMaxSize()
            // Own layer: the per-frame redraw re-records only this layer, never the cards and text above it.
            .graphicsLayer()
            .drawWithCache {
                // Rebuilt only when the colours change (track change crossfade), not every frame.
                val filters = arrayOf(c1.value, c2.value, c1.value).map { ColorFilter.tint(it, BlendMode.SrcIn) }
                val sx = size.width / 1920f
                val sy = size.height / 720f
                onDrawBehind {
                    val v = speedKmh.value
                    val glow = BlobMotion.glow(v, night)
                    BlobMotion.offsets(phase.floatValue, BlobMotion.amplitude(v), offsets)
                    for (i in BLOBS.indices) {
                        val b = BLOBS[i]
                        // Soft edge: the gradient covers the blob plus the 140 px blur radius on each side.
                        val d = (b.size + 2 * BLUR_PX) * sx
                        val cx = (b.cx + offsets[2 * i]) * sx
                        val cy = (b.cy + offsets[2 * i + 1]) * sy
                        drawImage(
                            image = mask,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(mask.width, mask.height),
                            dstOffset = IntOffset((cx - d / 2).roundToInt(), (cy - d / 2).roundToInt()),
                            dstSize = IntSize(d.roundToInt(), d.roundToInt()),
                            alpha = (glow * b.weight * awake.value).coerceIn(0f, 1f),
                            colorFilter = filters[i],
                            filterQuality = FilterQuality.Low,
                        )
                    }
                }
            },
    )
}

/**
 * The glow's strength on waking: 0 while asleep (standby or the backlight off), fading in to 1 over 600 ms when the
 * screen wakes, also after a process restart at ACC on, instead of popping (docs/MOTION.md "Colour"). Screenshot
 * tests start awake. Read `.value` only while drawing.
 */
@Composable
internal fun rememberWakeFade(active: Boolean): State<Float> {
    val motion = LocalMotion.current
    val testing = !LocalAnimate.current
    val awake = rememberMotionAnimatable(if (testing && active) 1f else 0f)
    LaunchedEffect(active, testing) {
        if (active) awake.animateTo(1f, motion.colorSpec(WAKE_FADE_MS)) else awake.snapTo(0f)
    }
    return awake.asState()
}

private class Blob(val cx: Float, val cy: Float, val size: Float, val weight: Float)

// Base positions from the mock: top-centre-left, middle-right, lower-left; weights 1, 0.75, 0.45.
private val BLOBS = listOf(
    Blob(cx = 760f, cy = 150f, size = 760f, weight = 1f),
    Blob(cx = 1480f, cy = 390f, size = 680f, weight = 0.75f),
    Blob(cx = 380f, cy = 600f, size = 560f, weight = 0.45f),
)
private const val BLUR_PX = 140f

/** The glow's fade-in on wake from standby (docs/MOTION.md "Colour"). */
internal const val WAKE_FADE_MS = 600
private const val MASK_PX = 64

/** White radial alpha falloff, close to a 140 px gaussian blur of a soft disc. */
private fun blobMask(px: Int): ImageBitmap {
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val r = px / 2f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            r, r, r,
            intArrayOf(0xFFFFFFFF.toInt(), 0xB3FFFFFF.toInt(), 0x4DFFFFFF, 0x14FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.3f, 0.58f, 0.8f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    Canvas(bmp).drawCircle(r, r, r, paint)
    return bmp.asImageBitmap().also { it.prepareToDraw() }
}
