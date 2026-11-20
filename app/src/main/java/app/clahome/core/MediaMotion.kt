package app.clahome.core

import kotlin.math.max
import kotlin.math.min

/**
 * The song-driven motion formulas (docs/DESIGN.md "Background" and "Music card", docs/REQUIREMENTS.md A3/A4),
 * in one pure place so the UI and the media area agree and the numbers are unit-tested.
 *
 * - Glow: DESIGN's curve `0.42 + v/700` (capped at 0.6) is rescaled into the owner's A3 cap of 39 % (owner decision
 *   2026-11-21, after a visual comparison), so it still rises with speed: parked 0.273, 126 km/h and up 0.39.
 *   Night (A11) caps it at 0.15.
 * - Visualiser energy: `0.45 + 0.55 · min(1, v/100)` multiplies the bar amplitude (D3).
 * - Motion never stops while the screen is on (A4): the phase rate and amplitude only grow with speed.
 */
object MediaMotion {
    /** A3: glow opacity never exceeds this (owner decision 2026-11-21). */
    const val MAX_GLOW = 0.39f

    /** A11: glow cap at night (low beam on). */
    const val NIGHT_GLOW = 0.15f

    private const val DESIGN_GLOW_BASE = 0.42f
    private const val DESIGN_GLOW_MAX = 0.6f

    /** Opacity of blob 1; blob 2 is x0.75 and blob 3 x0.45 of this (DESIGN). Always in 0..[MAX_GLOW]. */
    fun glowAlpha(speedKmh: Float, night: Boolean): Float {
        val v = max(0f, speedKmh)
        val design = min(DESIGN_GLOW_MAX, DESIGN_GLOW_BASE + v / 700f)
        val day = MAX_GLOW * design / DESIGN_GLOW_MAX
        return if (night) min(NIGHT_GLOW, day) else day
    }

    /** Multiplier for the visualiser bar amplitude: 0.45 parked, 1.0 from 100 km/h. */
    fun visualizerEnergy(speedKmh: Float): Float = 0.45f + 0.55f * min(1f, max(0f, speedKmh) / 100f)

    /** Blob phase rate in radians per second: `0.375 · (1 + v/30)`; > 0 even when parked. */
    fun phaseRatePerSec(speedKmh: Float): Float = 0.375f * (1f + max(0f, speedKmh) / 30f)

    /** Blob offset amplitude multiplier: `1 + v/160`. */
    fun amplitude(speedKmh: Float): Float = 1f + max(0f, speedKmh) / 160f

    /**
     * How much of the strongest song colour sits behind text on the music card: the card's c1 layer at 33 %. The
     * card has an opaque base (#0E0E12) under its tint, so no glow adds to it; [app.clahome.media.ArtColors] clamps
     * the card colours against this, and the glow colours separately (bright enough to see in the gaps).
     */
    const val CARD_TINT_ALPHA = 0.33f

    /** Opaque base of the music card under its tint. */
    const val CARD_BASE = 0xFF0E0E12.toInt()
}
