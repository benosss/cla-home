package app.clahome.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import app.clahome.core.CarState
import app.clahome.core.ConnectivityState
import app.clahome.core.MediaState
import app.clahome.core.Packages
import app.clahome.core.WeatherState
import app.clahome.media.picks.MusicPicks
import app.clahome.media.picks.Pick
import androidx.compose.ui.graphics.ImageBitmap
import app.clahome.ui.CarStatus
import app.clahome.ui.carStatus
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** What the Home page shows; built by UiModule from the graph. */
internal class HomeModel(
    val car: CarState,
    val media: MediaState?,
    val connectivity: ConnectivityState,
    val weather: WeatherState?,
    val wallMs: Long,
    val nowMs: State<Long>,
    val levels: State<FloatArray>,
    val speedKmh: State<Int>,
    val night: Boolean,
    /** Car card pill and border (doors red; low tyre or a dismissed warning amber). */
    val status: CarStatus = carStatus(car),
    /** Lockouts (A12): the empty state's app buttons open full-screen apps, so they lock while moving. */
    val moving: Boolean = false,
)

internal class HomeActions(
    val prev: () -> Unit,
    val playPause: () -> Unit,
    val next: () -> Unit,
    val openApp: (String) -> Unit,
    /** A Playlists cover: opens that playlist on the Media page (the cover's loaded art seeds its header). */
    val openPlaylist: ((Pick, ImageBitmap?) -> Unit)? = null,
)

/**
 * Home: info column (time/weather + car) and music card. The buttons over the Waze panel (expand, search) belong to
 * the map and live in the panel (UiModule's WazePanel): they stay still with it while the page changes or settles.
 */
@Composable
internal fun HomePage(m: HomeModel, a: HomeActions, picks: MusicPicks?, music: MusicCardMemory) {
    Box(Modifier.fillMaxSize()) {
        ClockCard(
            m.connectivity,
            m.weather,
            m.car.outsideTempC,
            m.wallMs,
            Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(Tokens.INFO_W.px, Tokens.CLOCK_CARD_H.px),
        )
        CarCard(m.car, m.status, Modifier.offset(Tokens.CONTENT_X.px, (Tokens.PAD + Tokens.CLOCK_CARD_H + Tokens.GAP).px).size(Tokens.INFO_W.px, Tokens.CAR_CARD_H.px))
        MusicCard(m, a, picks, music, Modifier.offset(Tokens.MUSIC_X.px, Tokens.PAD.px).size(Tokens.MUSIC_W.px, Tokens.USABLE_H.px))
    }
}

/**
 * linear-gradient(165°, c1@33% 0%, c2@12% 42%, rgba(14,14,18,0.92) 72%), drawn at draw time over an opaque #0E0E12
 * base, so the background glow never sits behind the card's text (A3: tint behind text stays dark; the glow can then
 * be bright enough to see elsewhere).
 */
internal fun Modifier.songTint(c1: State<Color>, c2: State<Color>, radius: Float): Modifier = drawBehind {
    drawRoundRect(MUSIC_CARD_BASE, cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius))
    val angle = (165.0 - 90.0) * PI / 180.0 // CSS angles start at "to top"
    val dx = cos(angle).toFloat()
    val dy = sin(angle).toFloat()
    val half = (kotlin.math.abs(size.width * dx) + kotlin.math.abs(size.height * dy)) / 2
    val center = Offset(size.width / 2, size.height / 2)
    val start = center - Offset(dx * half, dy * half)
    val end = center + Offset(dx * half, dy * half)
    val brush = Brush.linearGradient(
        0f to c1.value.copy(alpha = 0.33f),
        0.42f to c2.value.copy(alpha = 0.12f),
        0.72f to Color(0xEB0E0E12),
        1f to Color(0xEB0E0E12),
        start = start,
        end = end,
    )
    drawRoundRect(brush, cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius))
}

/** The music card's opaque base under the song tint (ArtColors clamps c1 against it). */
internal val MUSIC_CARD_BASE = Color(0xFF0E0E12)

internal fun appColor(pkg: String): Color = when (pkg) {
    Packages.SPOTIFY -> Tokens.SpotifyGreen
    Packages.YT_MUSIC -> Tokens.YtMusicRed
    else -> Tokens.Sub
}

/**
 * True when the playing source is Bluetooth audio from the phone, so the Media page marks the Bluetooth source as
 * active (B10, D5): the media area's [Packages.BT_AUDIO] (the stock BT module, parsed from its log), or a session
 * from the stock launcher or an Android Bluetooth A2DP sink.
 */
internal fun isBluetoothSource(pkg: String?): Boolean =
    pkg != null && (
        pkg == Packages.BT_AUDIO || pkg == Packages.STOCK_LAUNCHER || pkg == "com.android.bluetooth" ||
            pkg.contains("bluetooth", ignoreCase = true)
        )
