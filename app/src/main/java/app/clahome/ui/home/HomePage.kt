package app.clahome.ui.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.CarState
import app.clahome.core.ConnectionKind
import app.clahome.core.ConnectivityState
import app.clahome.core.MediaState
import app.clahome.core.Packages
import app.clahome.core.WeatherCondition
import app.clahome.core.WeatherState
import app.clahome.media.picks.MusicPicks
import app.clahome.ui.Attention
import app.clahome.ui.CarStatus
import app.clahome.ui.Format
import app.clahome.ui.STALE_ALPHA
import app.clahome.ui.carStatus
import app.clahome.ui.lowTyre
import app.clahome.ui.components.CarOutline
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.Divider
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.RollingText
import app.clahome.ui.is24Hour
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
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
)

/**
 * Home: info column (time/weather + car) and music card. The buttons over the Waze panel (expand, search) belong to
 * the map and live in the panel (UiModule's WazePanel): they stay still with it while the page changes or settles.
 */
@Composable
internal fun HomePage(m: HomeModel, a: HomeActions, picks: MusicPicks?, music: MusicCardMemory) {
    Box(Modifier.fillMaxSize()) {
        TimeWeatherCard(m, Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(Tokens.INFO_W.px, Tokens.INFO_CARD_H.px))
        CarCard(m.car, m.status, Modifier.offset(Tokens.CONTENT_X.px, (Tokens.PAD + Tokens.INFO_CARD_H + Tokens.GAP).px).size(Tokens.INFO_W.px, Tokens.INFO_CARD_H.px))
        MusicCard(m, a, picks, music, Modifier.offset(Tokens.MUSIC_X.px, Tokens.PAD.px).size(Tokens.MUSIC_W.px, Tokens.USABLE_H.px))
    }
}

@Composable
private fun TimeWeatherCard(m: HomeModel, modifier: Modifier) {
    val ink = LocalInk.current
    ClaCard(modifier, paddingTop = 26) {
        Column(Modifier.fillMaxSize()) {
            // Connection and phone; a tap opens the quick controls (Wi-Fi, mobile data, phone Bluetooth).
            app.clahome.ui.components.QuickControlsStatusLine(m.connectivity)
            Spacer(Modifier.height(10.px))
            // The minute rolls (a slow value, docs/MOTION.md); fixed-width figures, so nothing beside it shifts.
            RollingText(Format.time(m.wallMs, is24Hour()), style = text(88, FontWeight.SemiBold, letterSpacing = -3f))
            Spacer(Modifier.height(4.px))
            BasicText(Format.date(m.wallMs), style = sub(24))
            Spacer(Modifier.height(20.px))
            Divider()
            Spacer(Modifier.height(18.px))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(weatherIcon(m.weather), 46, ink.silver)
                Spacer(Modifier.width(16.px))
                // The car's own outside temperature wins over the forecast.
                val temp = m.car.outsideTempC ?: m.weather?.tempC
                RollingText(Format.temp(temp) ?: "—", style = text(46, FontWeight.SemiBold))
                Spacer(Modifier.width(16.px))
                BasicText(
                    m.weather?.label ?: if (temp != null) "Outside" else "No weather",
                    style = text(24),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun connectionLabel(c: ConnectivityState): String = when (c.kind) {
    ConnectionKind.SIM -> listOfNotNull("SIM", c.generation).joinToString(" ")
    ConnectionKind.WIFI -> "Wi-Fi"
    ConnectionKind.HOTSPOT -> "Hotspot"
    ConnectionKind.OFFLINE -> "Offline"
}

internal fun weatherIcon(w: WeatherState?) = when (w?.condition) {
    WeatherCondition.CLEAR -> if (w.isDay) Icons.Sun else Icons.Moon
    WeatherCondition.PARTLY_CLOUDY -> Icons.CloudSun
    WeatherCondition.CLOUDY -> Icons.Cloud
    WeatherCondition.FOG -> Icons.CloudFog
    WeatherCondition.DRIZZLE -> Icons.CloudDrizzle
    WeatherCondition.RAIN -> Icons.CloudRain
    WeatherCondition.SNOW -> Icons.CloudSnow
    WeatherCondition.THUNDERSTORM -> Icons.CloudLightning
    WeatherCondition.UNKNOWN, null -> Icons.CloudSun
}

/** Status colour for an attention level (colour is used only for status, A2). */
internal fun attentionColor(a: Attention): Color = when (a) {
    Attention.CRITICAL -> Tokens.Critical
    Attention.WARNING -> Tokens.Warning
    Attention.OK -> Tokens.Ok
    Attention.NONE -> Tokens.Sub
}

@Composable
private fun CarCard(car: CarState, status: CarStatus, modifier: Modifier) {
    // The whole card turns red or amber when something needs attention (A6), not just the pill.
    val (border, surface) = when (status.attention) {
        Attention.CRITICAL -> Tokens.Critical to Color(0xDB3A0D0D)
        Attention.WARNING -> Tokens.Warning to Color(0xDB281C06)
        else -> Tokens.CardBorder to Tokens.Card
    }
    val alert = status.attention == Attention.CRITICAL || status.attention == Attention.WARNING
    ClaCard(modifier, paddingTop = 28, border = border, borderWidth = if (alert) 2 else 1, surface = surface) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BasicText("CLA 180", style = text(24, FontWeight.SemiBold))
                Spacer(Modifier.weight(1f))
                Pill(status.text, attentionColor(status.attention))
            }
            Spacer(Modifier.height(24.px))
            // Stale values (E6) stay readable but dimmed; the pill says "No signal". They grey over 300 ms and come
            // back the same way (a status colour, docs/MOTION.md), read in the layer so the fade never recomposes.
            val live = rememberStaleAlpha(car.stale)
            Row(Modifier.graphicsLayer { alpha = live.value }, verticalAlignment = Alignment.CenterVertically) {
                CarOutline(car.doors, 62.px, 142.px)
                Spacer(Modifier.width(24.px))
                Column(verticalArrangement = Arrangement.spacedBy(20.px)) {
                    Row {
                        // The odometer, since this car never reports range; a nonzero range takes the slot back (B6).
                        val distance = app.clahome.ui.pages.distanceStat(car)
                        Stat(distance.label, distance.value, distance.unit, Modifier.width(STAT_COL_W.px), roll = true)
                        // This car's CAN box has no fuel field (B6, docs/car-data.md): the slot shows the average
                        // speed instead, unless a CAN box ever reports consumption.
                        val fuel = car.fuelL100
                        if (fuel != null) Stat("Fuel", String.format(java.util.Locale.UK, "%.1f", fuel), "L/100")
                        else app.clahome.ui.pages.avgSpeedStat(car).let {
                            // A value, or the short reason there is none yet (never a bare "—").
                            if (it.unit.isEmpty() && it.value != null) app.clahome.ui.pages.StatReason(it.label, it.value)
                            else Stat(it.label, it.value, it.unit, roll = true)
                        }
                    }
                    Row {
                        // The driver's side (right, RHD) set point, or "Off" (B7).
                        Stat("Climate", car.climate?.let { if (it.on) Format.temp(it.rightC) else "Off" }, null, Modifier.width(STAT_COL_W.px))
                        if (car.tpmsSupported) Stat("Tyres", if (lowTyre(car)) "Low" else "OK", null)
                        else Stat("Trip time", Format.hoursMinutes(car.tripTimeMin), null, roll = true)
                    }
                }
            }
        }
    }
}

/** The car card's values: 1 live, [STALE_ALPHA] stale, crossing over 300 ms either way. Read it in a layer block. */
@Composable
internal fun rememberStaleAlpha(stale: Boolean): State<Float> =
    animateFloatAsState(if (stale) STALE_ALPHA else 1f, LocalMotion.current.statusColorSpec(), label = "car-stale")

@Composable
internal fun Pill(label: String, color: Color) {
    Box(
        Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(999.px))
            .padding(horizontal = 14.px, vertical = 6.px),
    ) {
        BasicText(label, style = text(20, FontWeight.SemiBold, color = color), maxLines = 1)
    }
}

/**
 * A car card stat. [roll]: a slow value (odometer, range, average speed, trip time) whose changed digits roll
 * (docs/MOTION.md "Slow value changes"); anything that can change faster than once a second snaps.
 */
@Composable
private fun Stat(label: String, value: String?, unit: String?, modifier: Modifier = Modifier, roll: Boolean = false) {
    Column(modifier) {
        BasicText(label, style = sub(22))
        Spacer(Modifier.height(4.px))
        Row(verticalAlignment = Alignment.Bottom) {
            if (roll) RollingText(value ?: "—", style = text(30, FontWeight.SemiBold))
            else BasicText(value ?: "—", style = text(30, FontWeight.SemiBold))
            if (unit != null && value != null) {
                Spacer(Modifier.width(6.px))
                BasicText(unit, style = sub(20), modifier = Modifier.padding(bottom = 3.px))
            }
        }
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

/** The car card's first stat column: fits "70,129 km" (the odometer) with a clear gap before the second column. */
private const val STAT_COL_W = 146
