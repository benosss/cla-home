package app.clahome.media

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.palette.graphics.Palette
import app.clahome.core.MediaColors
import app.clahome.core.MediaMotion
import kotlin.math.pow

/**
 * Album-art colours (docs/DESIGN.md): c1 = vibrant/dominant, c2 = secondary. Text is never tinted; these only
 * drive the music card tint, the visualiser bars and the background glow.
 *
 * Two clamps, for two uses (REQUIREMENTS A3, D2):
 * - Card tint ([MediaColors.c1]/[MediaColors.c2]): the worst place for text is the top of the music card, where the
 *   c1 layer (33 %) sits over the card's opaque #0E0E12 base. Both colours are darkened, keeping their hue, until
 *   that stays at relative luminance <= [MAX_TINT_LUMINANCE].
 * - Glow ([MediaColors.glow1]/[MediaColors.glow2]): the blobs drift behind the cards at 42-55 % (night 31.5-41 %) and never sit behind
 *   the music card's text, so they keep hue and saturation with their brightness held in
 *   [GLOW_MIN_VALUE]..[GLOW_MAX_VALUE] (HSV) and a little chroma, so the song's colour is actually visible in the gaps.
 *   Behind other cards (86 % opaque) a full glow adds at most 0.55 × 0.14 ≈ 7.7 % under their text.
 * Near-black art falls back to the neutral colours.
 */
object ArtColors {
    const val MAX_TINT_LUMINANCE = 0.06

    /** Share of the song colour behind text on the music card (its c1 layer over the opaque base). */
    const val TINT_ALPHA: Float = MediaMotion.CARD_TINT_ALPHA

    /** The screen background under everything (#060608). */
    const val BACKGROUND = 0xFF060608.toInt()

    /** The music card's opaque base, under its tint. */
    const val CARD_BASE = MediaMotion.CARD_BASE

    /** Glow colours: HSV value kept in this range (bright enough to see at 27 %, never a white haze). */
    const val GLOW_MIN_VALUE = 0.6f
    const val GLOW_MAX_VALUE = 0.85f

    /** Glow colours with any colour at all get at least this HSV saturation; greys stay grey. */
    const val GLOW_MIN_SATURATION = 0.35f

    /** Colours whose brightest channel is below this read as black: the glow would vanish. */
    private const val MIN_CHANNEL = 28

    /** Runs Palette on a small copy of [art]; call off the main thread. */
    fun fromBitmap(art: Bitmap): MediaColors {
        val palette = Palette.from(art).maximumColorCount(16).resizeBitmapArea(PALETTE_AREA).generate()
        val c1 = palette.vibrantSwatch?.rgb ?: palette.dominantSwatch?.rgb ?: palette.mutedSwatch?.rgb
            ?: return MediaColors.Neutral
        val c2 = palette.darkVibrantSwatch?.rgb ?: palette.mutedSwatch?.rgb ?: palette.darkMutedSwatch?.rgb
            ?: palette.dominantSwatch?.rgb ?: c1
        return fromSwatches(c1, c2)
    }

    /** Pure part of [fromBitmap]: clamps two picked colours, once for the card tint and once for the glow. */
    fun fromSwatches(c1: Int, c2: Int): MediaColors {
        val neutral = MediaColors.Neutral
        if (isNearBlack(c1) && isNearBlack(c2)) return neutral
        val first = if (isNearBlack(c1)) neutral.c1.toArgbInt() else c1
        val second = if (isNearBlack(c2)) neutral.c2.toArgbInt() else c2
        return MediaColors(
            c1 = Color(clampForTint(first)),
            c2 = Color(clampForTint(second)),
            glow1 = Color(clampForGlow(first)),
            glow2 = Color(clampForGlow(second)),
        )
    }

    /** Darkens [argb] (keeping its hue) until [alpha] of it over [base] is dark enough for text. */
    fun clampForTint(
        argb: Int,
        alpha: Float = TINT_ALPHA,
        maxLuminance: Double = MAX_TINT_LUMINANCE,
        base: Int = CARD_BASE,
    ): Int {
        if (luminance(composite(argb, base, alpha)) <= maxLuminance) return argb or OPAQUE
        var lo = 0f
        var hi = 1f
        repeat(18) {
            val mid = (lo + hi) / 2
            if (luminance(composite(scale(argb, mid), base, alpha)) <= maxLuminance) lo = mid else hi = mid
        }
        return scale(argb, lo) or OPAQUE
    }

    /**
     * A glow colour from [argb]: same hue, HSV value held in [GLOW_MIN_VALUE]..[GLOW_MAX_VALUE], saturation at least
     * [GLOW_MIN_SATURATION] unless the colour is (nearly) grey, which stays grey.
     */
    fun clampForGlow(argb: Int): Int {
        val hsv = FloatArray(3)
        rgbToHsv(argb, hsv)
        if (hsv[1] >= GREY_SATURATION) hsv[1] = hsv[1].coerceAtLeast(GLOW_MIN_SATURATION)
        hsv[2] = hsv[2].coerceIn(GLOW_MIN_VALUE, GLOW_MAX_VALUE)
        return hsvToRgb(hsv) or OPAQUE
    }

    /** WCAG relative luminance of an opaque sRGB colour. */
    fun luminance(argb: Int): Double {
        fun ch(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch((argb shr 16) and 0xFF) + 0.7152 * ch((argb shr 8) and 0xFF) + 0.0722 * ch(argb and 0xFF)
    }

    /** Source-over blend in sRGB, as the Android renderer does. */
    fun composite(top: Int, bottom: Int, alpha: Float): Int {
        fun mix(shift: Int) = (((top shr shift) and 0xFF) * alpha + ((bottom shr shift) and 0xFF) * (1 - alpha)).toInt()
        return OPAQUE or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    private fun rgbToHsv(argb: Int, out: FloatArray) {
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        val h = when {
            d == 0f -> 0f
            max == r -> 60f * (((g - b) / d) % 6f)
            max == g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        out[0] = if (h < 0f) h + 360f else h
        out[1] = if (max == 0f) 0f else d / max
        out[2] = max
    }

    private fun hsvToRgb(hsv: FloatArray): Int {
        val (h, sat, v) = Triple(hsv[0], hsv[1], hsv[2])
        val c = v * sat
        val x = c * (1 - kotlin.math.abs((h / 60f) % 2f - 1))
        val m = v - c
        val (r, g, b) = when ((h / 60f).toInt().coerceIn(0, 5)) {
            0 -> Triple(c, x, 0f)
            1 -> Triple(x, c, 0f)
            2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c)
            4 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        fun ch(f: Float) = ((f + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    private fun isNearBlack(argb: Int): Boolean =
        maxOf((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF) < MIN_CHANNEL

    private fun scale(argb: Int, f: Float): Int {
        fun s(shift: Int) = (((argb shr shift) and 0xFF) * f).toInt().coerceIn(0, 255)
        return (s(16) shl 16) or (s(8) shl 8) or s(0)
    }

    private fun Color.toArgbInt(): Int {
        fun c(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
        return OPAQUE or (c(red) shl 16) or (c(green) shl 8) or c(blue)
    }

    private const val OPAQUE = 0xFF shl 24
    private const val PALETTE_AREA = 96 * 96
    private const val GREY_SATURATION = 0.08f
}
