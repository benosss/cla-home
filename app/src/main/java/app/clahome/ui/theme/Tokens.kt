package app.clahome.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.em
import app.clahome.R

/**
 * Design tokens: docs/DESIGN.md, refined by docs/DESIGN-v3.md. Sizes in the design are physical px on the 1920x720
 * screen. The colours are unchanged in v3; only where the metal appears changed (play button and active rail item).
 */
object Tokens {
    /** Piano black. */
    val Background = Color(0xFF060608)

    /** Console: the panels that remain, rgba(17,17,21,0.86). */
    val Card = Color(0xDB111115)
    val CardBorder = Color(0x14FFFFFF) // 8 % white

    /** Graphite: units, captions, secondary text (never darker: >= 6.5:1 on the panels). */
    val Sub = Color(0xFFA1A1A6)

    /** Brushed aluminium, for the play button and the active rail item only (through [Ink.metal]). */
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

    /** A control's surface inside a panel, rgba(255,255,255,0.07). */
    val Button = Color(0x12FFFFFF)

    /** A selected control (the playing source, the chosen option, shuffle or repeat on): brighter, never metal. */
    val Selected = Color(0x29FFFFFF) // 16 % white

    /** The ring of an outline icon button (the heart on Media). */
    val Outline = Color(0x3DFFFFFF) // 24 % white

    internal val Metal: Brush = Brush.verticalGradient(listOf(MetalTop, MetalBottom))

    // Fixed screen geometry (px).
    const val SCREEN_W = 1920
    const val SCREEN_H = 720
    const val PAD = 24
    const val GAP = 24
    const val RAIL_W = 112
    const val CONTENT_X = PAD + RAIL_W + GAP // 160
    const val INFO_W = 400
    const val MUSIC_X = CONTENT_X + INFO_W + GAP // 584
    const val MUSIC_W = 560
    const val WAZE_X = MUSIC_X + MUSIC_W + GAP // 1168
    const val WAZE_W = SCREEN_W - PAD - WAZE_X // 728
    const val USABLE_H = SCREEN_H - 2 * PAD // 672
}

/**
 * Corner radii in px (DESIGN-v3 "What reads as a default"): panels 28, controls inside panels 20, and the full pill
 * only for status chips. The transport row's round buttons (play, previous, next, shuffle, repeat) are circles.
 */
object Radius {
    const val PANEL = 28
    const val CONTROL = 20
    const val PILL = 999
}

/**
 * Text, icon and accent colours. Night (low beam) dims every white to #E0E0E0 (docs/DESIGN.md, REQUIREMENTS A11),
 * including the white end of the metal accent, so nothing on screen is brighter than #E0E0E0 at night.
 */
@Immutable
data class Ink(val primary: Color, val silver: Color, val metalTop: Color, val metalBottom: Color, val night: Boolean) {
    /**
     * The metal accent. DESIGN-v3 "Metal means press here": only the play button and the active rail item use it
     * (components/Components.kt: MetalCircle and RailItem). Content on it is [Tokens.OnMetal].
     */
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

// ---- Type ----

/**
 * D-DIN (Datto, SIL OFL 1.1; docs/THIRD_PARTY.md), an open-source revival of DIN 1451, the German road-sign
 * lettering. Bundled unmodified in res/font. Regular (400) and Bold (700) only: nothing thinner, because thin text
 * blurs on black at night.
 */
object Fonts {
    val Din: FontFamily = FontFamily(
        Font(R.font.d_din_regular, FontWeight.Normal),
        Font(R.font.d_din_bold, FontWeight.Bold),
    )

    /** The clocks only (Home and the rail). */
    val DinCondensed: FontFamily = FontFamily(
        Font(R.font.d_din_condensed_regular, FontWeight.Normal),
        Font(R.font.d_din_condensed_bold, FontWeight.Bold),
    )
}

/**
 * The type scale in px (DESIGN-v3 "Type"): The Elements of Typographic Style's steps 16/18/24/36/60 pt, x 1.5 for
 * this screen. Five sizes; every text in the UI uses one of them through a [TextRole].
 */
object TypeScale {
    const val CLOCK = 90
    const val BIG = 54
    const val TITLE = 36
    const val BODY = 27
    const val SECONDARY = 24

    /** Nothing on screen may be smaller (REQUIREMENTS A8, DESIGN-v3). */
    const val MIN_PX = 22

    val SIZES = listOf(CLOCK, BIG, TITLE, BODY, SECONDARY)
}

/** The named type roles (DESIGN-v3 "Type"). [bold] is the role's default weight; Bold may be used for emphasis. */
enum class TextRole(val px: Int, val condensed: Boolean, val bold: Boolean, val secondary: Boolean) {
    /** The Home clock: Condensed Bold with fixed-width figures. */
    CLOCK(TypeScale.CLOCK, condensed = true, bold = true, secondary = false),

    /** Big values: the track title on Media, the next-turn distance, the trip numbers on the Car page. */
    BIG(TypeScale.BIG, condensed = false, bold = true, secondary = false),

    /** Titles and values: the song title on Home, car stats, overlay titles, page titles. */
    TITLE(TypeScale.TITLE, condensed = false, bold = true, secondary = false),

    /** Body and labels: list rows, buttons, status rows (Bold for emphasis). */
    BODY(TypeScale.BODY, condensed = false, bold = false, secondary = false),

    /** Secondary: units, artist, captions, hints. Graphite. */
    SECONDARY(TypeScale.SECONDARY, condensed = false, bold = false, secondary = true),

    /** The clock at the top of the rail on the other pages: body size, Condensed Bold. */
    RAIL_CLOCK(TypeScale.BODY, condensed = true, bold = true, secondary = false),
}

/**
 * The one way to make a text style. Sizes come only from [role], so no call site picks an ad-hoc size, and weights
 * are only Regular or Bold.
 */
@Composable
@ReadOnlyComposable
fun textStyle(
    role: TextRole,
    bold: Boolean = role.bold,
    color: Color = if (role.secondary) Tokens.Sub else LocalInk.current.primary,
    align: TextAlign = TextAlign.Unspecified,
): TextStyle = with(LocalDensity.current) {
    TextStyle(
        color = color,
        fontFamily = if (role.condensed) Fonts.DinCondensed else Fonts.Din,
        fontSize = role.px.toSp(),
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        lineHeight = (role.px * 1.2f).toSp(),
        textAlign = align,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
    )
}

@Composable
@ReadOnlyComposable
fun clockStyle(): TextStyle = textStyle(TextRole.CLOCK)

@Composable
@ReadOnlyComposable
fun railClockStyle(): TextStyle = textStyle(TextRole.RAIL_CLOCK)

@Composable
@ReadOnlyComposable
fun bigStyle(color: Color = LocalInk.current.primary): TextStyle = textStyle(TextRole.BIG, color = color)

@Composable
@ReadOnlyComposable
fun titleStyle(color: Color = LocalInk.current.primary, align: TextAlign = TextAlign.Unspecified): TextStyle =
    textStyle(TextRole.TITLE, color = color, align = align)

@Composable
@ReadOnlyComposable
fun bodyStyle(bold: Boolean = false, color: Color = LocalInk.current.primary, align: TextAlign = TextAlign.Unspecified): TextStyle =
    textStyle(TextRole.BODY, bold = bold, color = color, align = align)

@Composable
@ReadOnlyComposable
fun secondaryStyle(color: Color = Tokens.Sub, bold: Boolean = false, align: TextAlign = TextAlign.Unspecified): TextStyle =
    textStyle(TextRole.SECONDARY, bold = bold, color = color, align = align)

/**
 * Advance widths of the digits 0-9 of each bundled D-DIN face, in font units ([UNITS_PER_EM] per em), from the fonts'
 * hmtx tables. D-DIN's figures are proportional (a "1" is two thirds as wide as a "0") and it has no `tnum` feature,
 * so [tabularFigures] uses these to give every digit the same width. FontAssetsTest re-reads the bundled TTFs and
 * fails if a font and this table ever disagree.
 */
internal object DinDigits {
    const val UNITS_PER_EM = 1000
    val REGULAR = intArrayOf(493, 329, 468, 495, 499, 484, 494, 431, 512, 494)
    val BOLD = intArrayOf(512, 348, 493, 504, 521, 497, 516, 457, 525, 516)
    val CONDENSED = intArrayOf(403, 274, 392, 405, 416, 398, 395, 361, 403, 395)
    val CONDENSED_BOLD = intArrayOf(409, 293, 397, 399, 427, 406, 400, 381, 410, 400)

    fun of(condensed: Boolean, bold: Boolean): IntArray = when {
        condensed && bold -> CONDENSED_BOLD
        condensed -> CONDENSED
        bold -> BOLD
        else -> REGULAR
    }
}

/**
 * [text] with fixed-width figures in [style]'s face, for anything that changes: the clocks, timers, speeds,
 * distances and trip values (DESIGN-v3 "Type"). Every digit gets letter spacing that tops its advance up to the
 * widest digit's (split evenly before and after the glyph, so each digit sits centred in its cell), and kerning is
 * off for the whole string, so "11:11" and "20:08" are exactly as wide and the colon never moves.
 */
fun tabularFigures(text: String, style: TextStyle): AnnotatedString {
    val advances = DinDigits.of(
        condensed = style.fontFamily == Fonts.DinCondensed,
        bold = (style.fontWeight ?: FontWeight.Normal) >= FontWeight.Bold,
    )
    val widest = advances.max()
    return buildAnnotatedString {
        append(text)
        addStyle(SpanStyle(fontFeatureSettings = NO_KERNING), 0, text.length)
        text.forEachIndexed { i, c ->
            if (c in '0'..'9') {
                val extra = widest - advances[c - '0']
                if (extra > 0) addStyle(SpanStyle(letterSpacing = (extra.toFloat() / DinDigits.UNITS_PER_EM).em), i, i + 1)
            }
        }
    }
}

private const val NO_KERNING = "'kern' 0"

/** [style]'s font size in px (1 em), for motion that is measured in em (the digit roll, docs/MOTION.md). */
fun emPx(style: TextStyle, density: androidx.compose.ui.unit.Density): Float = with(density) { style.fontSize.toPx() }
