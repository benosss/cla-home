package app.clahome.core

import kotlin.math.max
import kotlin.math.min

/**
 * The song-driven motion formulas (docs/DESIGN.md "Background" and "Music card", docs/REQUIREMENTS.md A3/A4/A11),
 * in one pure place so the UI and the media area agree and the numbers are unit-tested.
 *
 * - Glow (owner decision 2026-11-21, "at rest it is barely visible"): 0.39 parked, rising linearly with speed to
 *   0.47 at [GLOW_FULL_SPEED_KMH] (126 km/h, where DESIGN's `0.42 + v/700` curve reaches its 0.6 cap) and above.
 *   Night (A11) is 0.75 × the day value: 0.29 parked, 0.35 at most.
 * - Visualiser energy: `0.45 + 0.55 · min(1, v/100)` multiplies the bar amplitude (D3).
 * - Motion never stops while the screen is on (A4): the phase rate and amplitude only grow with speed.
 */
object MediaMotion {
    /** A3: glow opacity when parked (owner decision 2026-11-21). */
    const val MIN_GLOW = 0.39f

    /** A3: glow opacity never exceeds this; reached at [GLOW_FULL_SPEED_KMH] (owner decision 2026-11-21). */
    const val MAX_GLOW = 0.47f

    /** The speed at which the glow reaches [MAX_GLOW]. */
    const val GLOW_FULL_SPEED_KMH = 126f

    /** A11: at night (low beam on) the glow is this fraction of the day value. */
    const val NIGHT_FACTOR = 0.75f

    /** A11: the highest glow at night (0.75 × [MAX_GLOW] ≈ 0.35). */
    const val NIGHT_GLOW = MAX_GLOW * NIGHT_FACTOR

    /** Opacity of blob 1; blob 2 is x0.75 and blob 3 x0.45 of this (DESIGN). Always in [MIN_GLOW]·0.75..[MAX_GLOW]. */
    fun glowAlpha(speedKmh: Float, night: Boolean): Float {
        val t = min(1f, max(0f, speedKmh) / GLOW_FULL_SPEED_KMH)
        val day = MIN_GLOW + (MAX_GLOW - MIN_GLOW) * t
        return if (night) day * NIGHT_FACTOR else day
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
