package app.clahome.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import app.clahome.core.ConnectionKind
import app.clahome.core.ConnectivityState
import app.clahome.core.WeatherCondition
import app.clahome.core.WeatherState
import app.clahome.ui.Format
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.QuickControlsStatusLine
import app.clahome.ui.is24Hour
import app.clahome.ui.motion.RollingText
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import app.clahome.ui.theme.tx

/** The clock/weather card's sizes in px (round 3, owner decision 2026-11-22; docs/DESIGN.md "Home"). */
internal object ClockCardSpec {
    const val PAD_V = 26
    const val PAD_H = 32
    const val TIME = 84
    const val TIME_TRACKING = -3f
    const val DATE = 24
    const val DATE_GAP = 6
    const val DIVIDER_BELOW = 16
    const val WEATHER_ICON = 44
    const val WEATHER_TEMP = 44
    const val WEATHER_LABEL = 24
    const val WEATHER_GAP = 16
}

/**
 * The clock/weather card (400 x 288, top of the info column). Three rows spread evenly: the connection line (a tap
 * opens the quick controls), the time over the date, and the weather under a hairline. The car's own outside
 * temperature wins over the forecast's (A9); the minute and the temperature roll their changed digits (slow values,
 * docs/MOTION.md).
 */
@Composable
internal fun ClockCard(
    connectivity: ConnectivityState,
    weather: WeatherState?,
    outsideTempC: Float?,
    wallMs: Long,
    modifier: Modifier = Modifier,
) {
    val ink = LocalInk.current
    val s = ClockCardSpec
    // The card's own padding is drawn here: 26 above and below, 32 at the sides.
    ClaCard(modifier, padding = 0) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = s.PAD_H.px, vertical = s.PAD_V.px),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            QuickControlsStatusLine(connectivity, cardInset = IntOffset(s.PAD_H, s.PAD_V))
            Column {
                // Line height 1: the digits' box is exactly as tall as the type.
                RollingText(
                    Format.time(wallMs, is24Hour()),
                    style = text(s.TIME, FontWeight.SemiBold, letterSpacing = s.TIME_TRACKING).copy(lineHeight = s.TIME.tx),
                )
                Spacer(Modifier.height(s.DATE_GAP.px))
                // A box of line height 1 here and on the temperature (the text centred and drawn whole): the three rows
                // then leave about 12 px between the date and the divider (16 below it), so the hairline reads as a
                // divider, not the date's underline. (The theme's Trim.Both keeps the font's own height on one line.)
                BasicText(
                    Format.date(wallMs),
                    style = sub(s.DATE),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.height(s.DATE.px).wrapContentHeight(unbounded = true),
                )
            }
            Column {
                Box(Modifier.fillMaxWidth().height(1.px).background(Tokens.CardBorder))
                Spacer(Modifier.height(s.DIVIDER_BELOW.px))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(weatherIcon(weather), s.WEATHER_ICON, ink.silver)
                    Spacer(Modifier.width(s.WEATHER_GAP.px))
                    val temp = outsideTempC ?: weather?.tempC
                    RollingText(Format.temp(temp) ?: "—", style = text(s.WEATHER_TEMP, FontWeight.SemiBold), modifier = Modifier.height(s.WEATHER_TEMP.px).wrapContentHeight(unbounded = true))
                    Spacer(Modifier.width(s.WEATHER_GAP.px))
                    BasicText(
                        weatherLabel(weather, temp),
                        style = text(s.WEATHER_LABEL),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** The weather row's words: the forecast's condition, or what the number is when there is no forecast. */
internal fun weatherLabel(w: WeatherState?, temp: Float?): String = w?.label ?: if (temp != null) "Outside" else "No weather"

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
