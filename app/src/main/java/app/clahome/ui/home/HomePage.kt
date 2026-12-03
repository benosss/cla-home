package app.clahome.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.CarAudioSource
import app.clahome.core.CarState
import app.clahome.core.ConnectionKind
import app.clahome.core.ConnectivityState
import app.clahome.core.MediaColors
import app.clahome.core.MediaState
import app.clahome.core.MediaTargets
import app.clahome.core.Packages
import app.clahome.core.WeatherCondition
import app.clahome.core.WeatherState
import app.clahome.ui.Attention
import app.clahome.ui.CarStatus
import app.clahome.ui.Format
import app.clahome.ui.STALE_ALPHA
import app.clahome.ui.carStatus
import app.clahome.ui.lowTyre
import app.clahome.ui.components.CarOutline
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.Figures
import app.clahome.ui.components.IconTile
import app.clahome.ui.components.MetalCircle
import app.clahome.ui.components.ProgressBar
<<<<<<< HEAD
import app.clahome.ui.components.SignalBars
import app.clahome.ui.components.StatusPill
=======
>>>>>>> main
import app.clahome.ui.components.VisualizerBars
import app.clahome.ui.components.visualizerEnergy
import app.clahome.ui.components.tap
import app.clahome.ui.is24Hour
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Radius
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.bodyStyle
import app.clahome.ui.theme.clockStyle
import app.clahome.ui.theme.px
<<<<<<< HEAD
import app.clahome.ui.theme.secondaryStyle
import app.clahome.ui.theme.titleStyle
=======
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import kotlinx.coroutines.delay
>>>>>>> main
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
    val expandWaze: () -> Unit,
)

/** Home: info column (time and weather on the background, then the car card), music card, and the Waze expand button. */
@Composable
internal fun HomePage(m: HomeModel, a: HomeActions) {
    Box(Modifier.fillMaxSize()) {
        TimeAndWeather(m, Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(Tokens.INFO_W.px, INFO_HALF_H.px))
        CarCard(m.car, m.status, Modifier.offset(Tokens.CONTENT_X.px, (Tokens.PAD + INFO_HALF_H + Tokens.GAP).px).size(Tokens.INFO_W.px, INFO_HALF_H.px))
        MusicCard(m, a, Modifier.offset(Tokens.MUSIC_X.px, Tokens.PAD.px).size(Tokens.MUSIC_W.px, Tokens.USABLE_H.px))
        // The only thing we draw over Waze: expand to full screen (top-right, inset 24).
        Box(
            Modifier
                .offset((Tokens.WAZE_X + Tokens.WAZE_W - 24 - 80).px, (Tokens.PAD + 24).px)
                .size(80.px)
                .background(Color(0xE00A0A0C), RoundedCornerShape(Radius.CONTROL.px))
                .semantics { contentDescription = "Waze full screen" }
                .tap(onClick = a.expandWaze),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Expand, 34, LocalInk.current.silver)
        }
    }
}

/** Each half of the info column: (672 - 24) / 2. */
private const val INFO_HALF_H = 324

/** The panels' padding: text in the info column lines up with the car card's text below it. */
private const val INFO_INSET = 32

/**
 * Connection, phone, clock, date and weather (A6, A9). No box (DESIGN-v3): it sits directly on the background and
 * the drifting glow, left aligned with the car card's text. The clock is the one large thing here: D-DIN Condensed
 * Bold with fixed-width figures, so the minutes never shift the hours.
 */
@Composable
private fun TimeAndWeather(m: HomeModel, modifier: Modifier) {
    val ink = LocalInk.current
<<<<<<< HEAD
    // Two groups: the status line, clock and date at the top (the status line level with the music card's source
    // line), the weather at the bottom of the half, one gap above the car card.
    Column(modifier.padding(start = INFO_INSET.px, end = INFO_INSET.px, top = INFO_INSET.px, bottom = Tokens.GAP.px)) {
        StatusItems(m.connectivity)
        Spacer(Modifier.height(20.px))
        Figures(Format.time(m.wallMs, is24Hour()), clockStyle())
        Spacer(Modifier.height(12.px))
        BasicText(Format.date(m.wallMs), style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(weatherIcon(m.weather), 46, ink.silver)
            Spacer(Modifier.width(18.px))
            // The car's own outside temperature wins over the forecast (A9: shown once).
            val temp = m.car.outsideTempC ?: m.weather?.tempC
            Figures(Format.temp(temp) ?: "—", titleStyle())
            Spacer(Modifier.width(18.px))
            BasicText(
                m.weather?.label ?: if (temp != null) "Outside" else "No weather yet",
                style = bodyStyle(color = ink.silver),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The status line as separate items (DESIGN-v3: no middle dots): the connection with its signal bars, then the
 * connected phone with its own icon.
 */
@Composable
private fun StatusItems(c: ConnectivityState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SignalBars(if (c.kind == ConnectionKind.OFFLINE) 0 else c.bars, Tokens.Sub)
        Spacer(Modifier.width(10.px))
        BasicText(connectionLabel(c), style = secondaryStyle(), maxLines = 1)
        c.phoneName?.let { phone ->
            Spacer(Modifier.width(28.px))
            Icon(Icons.Smartphone, 24, Tokens.Sub)
            Spacer(Modifier.width(8.px))
            BasicText(phone, style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
=======
    ClaCard(modifier, paddingTop = 26) {
        Column(Modifier.fillMaxSize()) {
            // Connection and phone; a tap opens the quick controls (Wi-Fi, mobile data, phone Bluetooth).
            app.clahome.ui.components.QuickControlsStatusLine(m.connectivity)
            Spacer(Modifier.height(10.px))
            BasicText(Format.time(m.wallMs, is24Hour()), style = text(88, FontWeight.SemiBold, letterSpacing = -3f))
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
                BasicText(Format.temp(temp) ?: "—", style = text(46, FontWeight.SemiBold))
                Spacer(Modifier.width(16.px))
                BasicText(
                    m.weather?.label ?: if (temp != null) "Outside" else "No weather",
                    style = text(24),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
>>>>>>> main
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

@Composable
private fun CarCard(car: CarState, status: CarStatus, modifier: Modifier) {
    // The whole card turns red or amber when something needs attention (A6), not just the pill: it keeps its box
    // because it changes colour as one unit (DESIGN-v3).
    val (border, surface) = when (status.attention) {
        Attention.CRITICAL -> Tokens.Critical to Color(0xDB3A0D0D)
        Attention.WARNING -> Tokens.Warning to Color(0xDB281C06)
        else -> Tokens.CardBorder to Tokens.Card
    }
    val alert = status.attention == Attention.CRITICAL || status.attention == Attention.WARNING
    ClaCard(modifier, paddingTop = 28, border = border, borderWidth = if (alert) 2 else 1, surface = surface) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BasicText("CLA 180", style = bodyStyle(bold = true))
                Spacer(Modifier.weight(1f))
                StatusPill(status.text, attentionColor(status.attention))
            }
<<<<<<< HEAD
            // The body sits centred in the room under the header. Stale values (E6) stay readable but dimmed; the
            // pill says "No signal".
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.CenterStart) {
                Row(Modifier.then(if (car.stale) Modifier.alpha(STALE_ALPHA) else Modifier), verticalAlignment = Alignment.CenterVertically) {
                    CarOutline(car.doors, 62.px, 142.px)
                    Spacer(Modifier.width(24.px))
                    Column(verticalArrangement = Arrangement.spacedBy(16.px)) {
                        Row {
                            Stat("Range", car.rangeKm?.takeIf { it > 0 }?.toString(), "km", Modifier.width(STAT_COLUMN_W.px))
                            // This car's CAN box has no fuel field (B6, docs/car-data.md): the slot shows the average
                            // speed instead, unless a CAN box ever reports consumption.
                            val fuel = car.fuelL100
                            if (fuel != null) Stat("Fuel", String.format(java.util.Locale.UK, "%.1f", fuel), "L/100")
                            else Stat("Avg speed", car.avgSpeedKmh?.toString(), "km/h")
                        }
                        Row {
                            // The driver's side (right, RHD) set point, or "Off" (B7).
                            Stat("Climate", car.climate?.let { if (it.on) Format.temp(it.rightC) else "Off" }, null, Modifier.width(STAT_COLUMN_W.px))
                            if (car.tpmsSupported) Stat("Tyres", if (lowTyre(car)) "Low" else "OK", null)
                            else Stat("Trip time", Format.hoursMinutes(car.tripTimeMin), null)
                        }
=======
            Spacer(Modifier.height(24.px))
            // Stale values (E6) stay readable but dimmed; the pill says "No signal".
            Row(Modifier.then(if (car.stale) Modifier.alpha(STALE_ALPHA) else Modifier), verticalAlignment = Alignment.CenterVertically) {
                CarOutline(car.doors, 62.px, 142.px)
                Spacer(Modifier.width(24.px))
                Column(verticalArrangement = Arrangement.spacedBy(20.px)) {
                    Row {
                        // The odometer, since this car never reports range; a nonzero range takes the slot back (B6).
                        val distance = app.clahome.ui.pages.distanceStat(car)
                        Stat(distance.label, distance.value, distance.unit, Modifier.width(STAT_COL_W.px))
                        // This car's CAN box has no fuel field (B6, docs/car-data.md): the slot shows the average
                        // speed instead, unless a CAN box ever reports consumption.
                        val fuel = car.fuelL100
                        if (fuel != null) Stat("Fuel", String.format(java.util.Locale.UK, "%.1f", fuel), "L/100")
                        else app.clahome.ui.pages.avgSpeedStat(car).let {
                            // A value, or the short reason there is none yet (never a bare "—").
                            if (it.unit.isEmpty() && it.value != null) app.clahome.ui.pages.StatReason(it.label, it.value)
                            else Stat(it.label, it.value, it.unit)
                        }
                    }
                    Row {
                        // The driver's side (right, RHD) set point, or "Off" (B7).
                        Stat("Climate", car.climate?.let { if (it.on) Format.temp(it.rightC) else "Off" }, null, Modifier.width(STAT_COL_W.px))
                        if (car.tpmsSupported) Stat("Tyres", if (lowTyre(car)) "Low" else "OK", null)
                        else Stat("Trip time", Format.hoursMinutes(car.tripTimeMin), null)
>>>>>>> main
                    }
                }
            }
        }
    }
}

/**
 * The car card's first stat column ("1024 km" fits); the second gets the rest of the 400 px column, 124 px, which
 * holds "108 km/h" (fixed-width figures).
 */
private const val STAT_COLUMN_W = 126

/** Status colour for an attention level (colour is used only for status, A2). */
internal fun attentionColor(a: Attention): Color = when (a) {
    Attention.CRITICAL -> Tokens.Critical
    Attention.WARNING -> Tokens.Warning
    Attention.OK -> Tokens.Ok
    Attention.NONE -> Tokens.Sub
}

/** A car stat read like the instrument cluster: a bright number with its small grey unit on the same baseline. */
@Composable
private fun Stat(label: String, value: String?, unit: String?, modifier: Modifier = Modifier) {
    Column(modifier) {
        BasicText(label, style = secondaryStyle(), maxLines = 1)
        Spacer(Modifier.height(2.px))
        Row {
            Figures(value ?: "—", titleStyle(), Modifier.alignByBaseline())
            if (unit != null && value != null) {
                Spacer(Modifier.width(6.px))
                BasicText(unit, style = secondaryStyle(), modifier = Modifier.alignByBaseline(), maxLines = 1)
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

@Composable
private fun MusicCard(m: HomeModel, a: HomeActions, modifier: Modifier) {
    val media = m.media
    val colors = media?.colors ?: MediaColors.Neutral
    val c1 = animateColorAsState(colors.c1, tween(1_500), label = "card-c1")
    val c2 = animateColorAsState(colors.c2, tween(1_500), label = "card-c2")
    val shape = RoundedCornerShape(Radius.PANEL.px)
    Box(
        modifier
            .then(if (media != null) Modifier.songTint(c1, c2, Radius.PANEL.toFloat()) else Modifier.background(Color(0xE6141418), shape))
            .border(1.px, Color(0x1AFFFFFF), shape)
            .padding(32.px),
    ) {
        if (media == null) EmptyMusic(a, m.moving) else NowPlaying(m, media, a, c1, c2)
    }
}

@Composable
private fun NowPlaying(m: HomeModel, media: MediaState, a: HomeActions, c1: State<Color>, c2: State<Color>) {
    val ink = LocalInk.current
    // The unit is only heard while the car is on AUX: say so, with the way to the car's own audio screen.
    val audioHint = carAudioHint(m.car, media)
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Recomposes only when the notice flips, not on every tick.
            val handoff by remember(media) { derivedStateOf { media.showsHandoffNotice(m.nowMs.value) } }
            Box(Modifier.size(10.px).background(appColor(media.appPackage), CircleShape))
            Spacer(Modifier.width(10.px))
            BasicText(if (handoff) "Continued from iPhone" else media.appLabel, style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(18.px))
<<<<<<< HEAD
        val artShape = RoundedCornerShape(Radius.CONTROL.px)
        Box(
            Modifier
                .fillMaxWidth()
                .height(200.px)
                // Soft shadow in c1; the colour is read in the layer block so the crossfade doesn't recompose.
                .graphicsLayer {
                    shadowElevation = 28f
                    shape = artShape
                    clip = true
                    ambientShadowColor = c1.value
                    spotShadowColor = c1.value
                }
                .background(Color(0xFF1A1A1F)),
            contentAlignment = Alignment.Center,
        ) {
            val art = media.art
            if (art != null) {
                Image(
                    bitmap = art,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = if (m.night) 0.7f else 1f,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(Icons.Music, 64, ink.silver.copy(alpha = 0.35f))
            }
        }
=======
        Artwork(m, media, a, c1, height = if (audioHint != null) ART_H_WITH_HINT else ART_H)
>>>>>>> main
        Spacer(Modifier.height(18.px))
        if (audioHint != null) {
            // In place of the visualiser: what it would show isn't reaching the speakers anyway.
            CarAudioHint(audioHint) { a.openApp(MediaTargets.CAR_AUDIO) }
        } else {
            val energy = remember { derivedStateOf { visualizerEnergy(m.speedKmh.value) } }
            VisualizerBars(m.levels, bars = 40, barWidth = 8, maxHeight = 44, energy = energy, c1 = c1, c2 = c2)
        }
        Spacer(Modifier.height(20.px))
        BasicText(media.title, style = titleStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(8.px))
        BasicText(media.artist.orEmpty(), style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(22.px))
        val now = m.nowMs
        ProgressBar(
            fraction = { if (media.durationMs > 0) media.positionAt(now.value).toFloat() / media.durationMs else 0f },
            color = ink.silver,
        )
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(56.px, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            IconTile(Icons.SkipBack, size = 88, iconSize = 48, round = true, tint = ink.silver, contentDescription = "Previous", onClick = a.prev)
            MetalCircle(92, if (media.isPlaying) Icons.Pause else Icons.Play, 38, onClick = a.playPause)
            IconTile(Icons.SkipForward, size = 88, iconSize = 48, round = true, tint = ink.silver, contentDescription = "Next", onClick = a.next)
        }
    }
}

/** Artwork heights on the music card: normal, and with the car-audio hint below it. */
private const val ART_H = 200
private const val ART_H_WITH_HINT = 136

/** How long the "Opens when you're parked" hint stays on the artwork after a tap while moving. */
internal const val ART_LOCKED_HINT_MS = 2_500L

/**
 * The album art. A tap opens the song in its app ([artworkTarget]); while moving, full app screens are locked (A12),
 * so the tap shows the lock hint on the art instead ([artworkLocked]).
 */
@Composable
private fun Artwork(m: HomeModel, media: MediaState, a: HomeActions, c1: State<Color>, height: Int) {
    val ink = LocalInk.current
    val artShape = RoundedCornerShape(20.px)
    val locked = artworkLocked(media.appPackage, m.moving)
    var lockedTapped by remember { mutableStateOf(false) }
    val animate = LocalAnimate.current
    LaunchedEffect(lockedTapped, animate) {
        // Screenshot tests (no animation) keep the hint up so it can be captured.
        if (lockedTapped && animate) {
            delay(ART_LOCKED_HINT_MS)
            lockedTapped = false
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .height(height.px)
            // Soft shadow in c1; the colour is read in the layer block so the crossfade doesn't recompose.
            .graphicsLayer {
                shadowElevation = 28f
                shape = artShape
                clip = true
                ambientShadowColor = c1.value
                spotShadowColor = c1.value
            }
            .background(Color(0xFF1A1A1F))
            .semantics { contentDescription = "Open ${media.appLabel}" }
            .tap { if (locked) lockedTapped = true else a.openApp(artworkTarget(media.appPackage)) },
        contentAlignment = Alignment.Center,
    ) {
        val art = media.art
        if (art != null) {
            Image(
                bitmap = art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = if (m.night) 0.7f else 1f,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(Icons.Music, 64, ink.silver.copy(alpha = 0.35f))
        }
        if (locked && lockedTapped) {
            Box(Modifier.fillMaxSize().background(Color(0xB30A0A0C)), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Lock, 28, ink.silver)
                    Spacer(Modifier.width(12.px))
                    BasicText(ARTWORK_LOCKED_HINT, style = text(24, FontWeight.SemiBold))
                }
            }
        }
    }
}

/** The lock hint on the artwork while moving (the same words as the empty card's app buttons). */
internal const val ARTWORK_LOCKED_HINT = "Opens when you're parked"

/** "The car is on Radio…" with the button to the car's own audio screen, where the owner picks AUX. */
@Composable
private fun CarAudioHint(message: String, onOpen: () -> Unit) {
    val ink = LocalInk.current
    val shape = RoundedCornerShape(20.px)
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0x0FFFFFFF), shape)
            .border(1.px, Tokens.Warning.copy(alpha = 0.45f), shape)
            .padding(horizontal = 18.px, vertical = 14.px),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.VolumeMute, 28, Tokens.Warning)
            Spacer(Modifier.width(12.px))
            BasicText(message, style = text(22, FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(12.px))
        Row(
            Modifier
                .fillMaxWidth()
                .height(80.px)
                .background(Tokens.Button, RoundedCornerShape(24.px))
                .tap(onClick = onOpen),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Radio, 28, ink.silver)
            Spacer(Modifier.width(12.px))
            BasicText(CAR_AUDIO_BUTTON, style = text(24, FontWeight.SemiBold))
        }
    }
}

internal const val CAR_AUDIO_BUTTON = "Open the car's radio"

/**
 * The music card's car-audio hint, or null. The unit's sound only reaches the speakers while the car's own audio
 * system is on AUX, so while something plays on the unit and the car reports another source, the card says which one.
 * No hint while paused, on AUX, for a source we can't name (unknown code, or a code that names a screen rather than a
 * source), or while the car data is stale (the source may have changed since).
 */
internal fun carAudioHint(car: CarState, media: MediaState?): String? {
    if (media == null || !media.isPlaying || car.stale) return null
    val source = car.audioSource ?: return null
    return when {
        source == CarAudioSource.AUX -> null
        source == CarAudioSource.POWER_OFF -> "The car's audio is off. Switch it to AUX to hear this."
        else -> source.label?.let { "The car is on $it. Switch it to AUX to hear this." }
    }
}

/**
 * What a tap on the artwork opens: the app playing (at the current song, see `MediaRepository.openApp`), or for the
 * phone's Bluetooth audio the stock BT music screen.
 */
internal fun artworkTarget(pkg: String): String = if (isBluetoothSource(pkg)) Packages.BT_AUDIO else pkg

/**
 * The artwork tap is locked while moving (A12: full app screens only when parked), except for the stock BT music
 * screen (a car driving UI, like the Media page's Bluetooth source) and CarPlay (owner decision).
 */
internal fun artworkLocked(pkg: String, moving: Boolean): Boolean =
    moving && !isBluetoothSource(pkg) && pkg != Packages.ZLINK

@Composable
private fun EmptyMusic(a: HomeActions, moving: Boolean) {
    val ink = LocalInk.current
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(Icons.Music, 72, ink.silver.copy(alpha = 0.5f))
        Spacer(Modifier.height(24.px))
        BasicText("Nothing playing", style = titleStyle())
        Spacer(Modifier.height(12.px))
        BasicText(if (moving) "Music apps open when you're parked" else "Play music here or on your phone", style = secondaryStyle())
        Spacer(Modifier.height(40.px))
        Row(horizontalArrangement = Arrangement.spacedBy(20.px)) {
            // These open the apps full screen: only when parked (A12).
            AppButton("Spotify", Tokens.SpotifyGreen, locked = moving) { a.openApp(Packages.SPOTIFY) }
            AppButton("YT Music", Tokens.YtMusicRed, locked = moving) { a.openApp(Packages.YT_MUSIC) }
        }
    }
}

@Composable
private fun AppButton(label: String, dot: Color, locked: Boolean, onClick: () -> Unit) {
    val ink = LocalInk.current
    Row(
        Modifier
            .height(88.px)
            // Locked (moving): no button surface, so it doesn't invite a tap that does nothing (A12).
            .then(if (locked) Modifier.alpha(0.45f) else Modifier.background(Tokens.Button, RoundedCornerShape(Radius.CONTROL.px)))
            .tap(enabled = !locked, onClick = onClick)
            .padding(horizontal = 28.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (locked) Icon(Icons.Lock, 24, ink.silver.copy(alpha = 0.6f)) else Box(Modifier.size(12.px).background(dot, CircleShape))
        Spacer(Modifier.width(12.px))
        BasicText(label, style = bodyStyle(bold = true, color = if (locked) Tokens.Sub else ink.primary))
    }
}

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
