package app.clahome.media

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.palette.graphics.Palette
import app.clahome.core.MediaColors
import kotlin.math.pow

/**
 * Album-art colours (docs/DESIGN.md): c1 = vibrant/dominant, c2 = secondary. Both are clamped so the music
 * card tint behind text stays dark: the card's c1 layer composited over the card stays at relative luminance
 * <= [MAX_TINT_LUMINANCE]. Text is never tinted.
 */
object ArtColors {
    const val MAX_TINT_LUMINANCE = 0.06

    /** Alpha of the strongest tint layer on the music card (c1 at 33 %). */
    const val TINT_ALPHA = 0.33f

    /** The card colour under the tint, rgba(14,14,18,0.92) over #060608. */
    private const val BASE = 0xFF0D0D11.toInt()

    /** Runs Palette on a small copy of [art]; call off the main thread. */
    fun fromBitmap(art: Bitmap): MediaColors {
        val palette = Palette.from(art).maximumColorCount(16).resizeBitmapArea(PALETTE_AREA).generate()
        val c1 = palette.vibrantSwatch?.rgb ?: palette.dominantSwatch?.rgb ?: palette.mutedSwatch?.rgb
            ?: return MediaColors.Neutral
        val c2 = palette.darkVibrantSwatch?.rgb ?: palette.mutedSwatch?.rgb ?: palette.darkMutedSwatch?.rgb
            ?: palette.dominantSwatch?.rgb ?: c1
        return MediaColors(c1 = Color(clampForTint(c1)), c2 = Color(clampForTint(c2)))
    }

    /** Darkens [argb] (keeping its hue) until [TINT_ALPHA] of it over the card is dark enough for text. */
    fun clampForTint(argb: Int, alpha: Float = TINT_ALPHA, maxLuminance: Double = MAX_TINT_LUMINANCE): Int {
        if (luminance(composite(argb, BASE, alpha)) <= maxLuminance) return argb or OPAQUE
        var lo = 0f
        var hi = 1f
        repeat(18) {
            val mid = (lo + hi) / 2
            if (luminance(composite(scale(argb, mid), BASE, alpha)) <= maxLuminance) lo = mid else hi = mid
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

    private fun scale(argb: Int, f: Float): Int {
        fun s(shift: Int) = (((argb shr shift) and 0xFF) * f).toInt().coerceIn(0, 255)
        return (s(16) shl 16) or (s(8) shl 8) or s(0)
    }

    private const val OPAQUE = 0xFF shl 24
    private const val PALETTE_AREA = 96 * 96
}
