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
 * Contrast clamp (REQUIREMENTS A3, D2): the worst place for text is the top of the music card, where the card's
 * c1 layer (33 %) sits over a glow blob of the same colour at full strength (35 %, see [MediaMotion]). Both
 * colours are darkened, keeping their hue, until that stack over the background stays at relative luminance
 * <= [MAX_TINT_LUMINANCE]. Near-black art falls back to the neutral colours so the glow stays visible.
 */
object ArtColors {
    const val MAX_TINT_LUMINANCE = 0.06

    /** Share of the song colour behind text in the worst case (card tint over a full glow blob). */
    val TINT_ALPHA: Float = MediaMotion.worstCaseTintCoverage

    /** The screen background under everything (#060608). */
    const val BACKGROUND = 0xFF060608.toInt()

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

    /** Pure part of [fromBitmap]: clamps two picked colours. */
    fun fromSwatches(c1: Int, c2: Int): MediaColors {
        val neutral = MediaColors.Neutral
        val first = if (isNearBlack(c1)) neutral.c1.toArgbInt() else c1
        val second = if (isNearBlack(c2)) neutral.c2.toArgbInt() else c2
        return MediaColors(c1 = Color(clampForTint(first)), c2 = Color(clampForTint(second)))
    }

    /** Darkens [argb] (keeping its hue) until [alpha] of it over [base] is dark enough for text. */
    fun clampForTint(
        argb: Int,
        alpha: Float = TINT_ALPHA,
        maxLuminance: Double = MAX_TINT_LUMINANCE,
        base: Int = BACKGROUND,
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
}
