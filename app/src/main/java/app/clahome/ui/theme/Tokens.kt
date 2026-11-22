package app.clahome.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit

/** Design tokens from docs/DESIGN.md. Sizes in the design are physical px on the 1920x720 screen. */
object Tokens {
    val Background = Color(0xFF060608)
    val Card = Color(0xDB111115) // rgba(17,17,21,0.86)
    val CardBorder = Color(0x14FFFFFF) // 8 % white
    val Sub = Color(0xFFA1A1A6)
    val MetalTop = Color(0xFFF5F6F8)
    val MetalBottom = Color(0xFFAEB3BB)
    val OnMetal = Color(0xFF0B0B0D)
    val Ok = Color(0xFF34D399)
    val Warning = Color(0xFFF59E0B)
    val Critical = Color(0xFFEF4444)
    val CriticalSurface = Color(0xFF3A0D0D)
    val WarningSurface = Color(0xF5281C06) // rgba(40,28,6,0.96)
    val Answer = Color(0xFF22C55E)
    val SpotifyGreen = Color(0xFF1ED760)
    val YtMusicRed = Color(0xFFFF0033)
    val Button = Color(0x12FFFFFF) // rgba(255,255,255,0.07)

    val Metal: Brush = Brush.verticalGradient(listOf(MetalTop, MetalBottom))

    // Fixed screen geometry (px). Left to right: the page content, then the icon rail at the RIGHT edge, nearest the
    // driver in this right-hand-drive car (owner decision 2026-11-21). On Home the content is the info column, the
    // music card and the Waze panel.
    const val SCREEN_W = 1920
    const val SCREEN_H = 720
    const val PAD = 24
    const val GAP = 24
    const val USABLE_H = SCREEN_H - 2 * PAD // 672
    const val RAIL_W = 112
    const val RAIL_X = SCREEN_W - PAD - RAIL_W // 1784
    const val CONTENT_X = PAD // 24
    const val CONTENT_RIGHT = RAIL_X - GAP // 1760: every page's content ends here, one gap before the rail
    const val CONTENT_W = CONTENT_RIGHT - CONTENT_X // 1736
    const val INFO_W = 400
    /** The info column (round 3, owner decision 2026-11-22): the clock/weather card above the car card. */
    const val CLOCK_CARD_H = 288
    const val CAR_CARD_H = USABLE_H - GAP - CLOCK_CARD_H // 360
    const val MUSIC_X = CONTENT_X + INFO_W + GAP // 448
    const val MUSIC_W = 560
    const val WAZE_X = MUSIC_X + MUSIC_W + GAP // 1032
    const val WAZE_W = CONTENT_RIGHT - WAZE_X // 728
}

/**
 * Text, icon and accent colours. Night (low beam) dims every white to #E0E0E0 (docs/DESIGN.md, REQUIREMENTS A11),
 * including the white end of the metal accent, so nothing on screen is brighter than #E0E0E0 at night.
 */
@Immutable
data class Ink(val primary: Color, val silver: Color, val metalTop: Color, val metalBottom: Color, val night: Boolean) {
    /** The metal accent (active rail item, play button, primary buttons). Content on it is [Tokens.OnMetal]. */
    val metal: Brush get() = if (night) NightMetal else Tokens.Metal

    companion object {
        val Day = Ink(primary = Color.White, silver = Color(0xFFE6E8EB), metalTop = Tokens.MetalTop, metalBottom = Tokens.MetalBottom, night = false)
        val Night = Ink(primary = Color(0xFFE0E0E0), silver = Color(0xFFD9DBDE), metalTop = Color(0xFFE0E0E0), metalBottom = Color(0xFFA2A7AF), night = true)
        private val NightMetal: Brush = Brush.verticalGradient(listOf(Night.metalTop, Night.metalBottom))
    }
}

val LocalInk = staticCompositionLocalOf { Ink.Day }

/** False in screenshot tests: no per-frame loops, deterministic frames. */
val LocalAnimate = staticCompositionLocalOf { true }

/** Wall clock for the clock and date (fixed in screenshot tests). */
val LocalWallClock = compositionLocalOf<() -> Long> { System::currentTimeMillis }

/** Physical px → dp (1 dp = 1.5 px on the unit). */
val Int.px: Dp
    @Composable @ReadOnlyComposable
    get() = with(LocalDensity.current) { this@px.toDp() }

val Float.px: Dp
    @Composable @ReadOnlyComposable
    get() = with(LocalDensity.current) { this@px.toDp() }

/** Physical px → sp for font sizes. */
val Int.tx: TextUnit
    @Composable @ReadOnlyComposable
    get() = with(LocalDensity.current) { this@tx.toSp() }

/** Text style in physical px. Never below weight 400 (it blurs on black at night). */
@Composable
@ReadOnlyComposable
fun text(
    size: Int,
    weight: FontWeight = FontWeight.Normal,
    color: Color = LocalInk.current.primary,
    letterSpacing: Float = 0f,
): TextStyle = with(LocalDensity.current) {
    TextStyle(
        color = color,
        fontSize = size.toSp(),
        fontWeight = weight,
        letterSpacing = letterSpacing.toSp(),
        lineHeight = (size * 1.2f).toSp(),
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
    )
}

@Composable
@ReadOnlyComposable
fun sub(size: Int, weight: FontWeight = FontWeight.Normal): TextStyle = text(size, weight, Tokens.Sub)
