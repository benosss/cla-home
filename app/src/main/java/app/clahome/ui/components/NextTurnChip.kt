package app.clahome.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.Maneuver
import app.clahome.core.NextTurn
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Radius
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.bigStyle
import app.clahome.ui.theme.px
import app.clahome.ui.theme.secondaryStyle

/** What a tap on the next-turn chip does: back to Home, where the map is (provided by the UI root). */
val LocalNextTurnClick = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * Waze's next turn on the pages other than Home (REQUIREMENTS C3; DESIGN "Up next"): 88 tall, turn icon 40, the
 * distance as a big value (54 px bold, fixed-width figures, so it doesn't jitter as it counts down) and the street
 * as secondary text. Waze itself keeps navigating in the background; a tap goes back to the map on Home.
 */
@Composable
fun NextTurnChip(turn: NextTurn, modifier: Modifier = Modifier, maxWidth: Int = 520) {
    val ink = LocalInk.current
    val onClick = LocalNextTurnClick.current
    Row(
        modifier
            .then(if (onClick != null) Modifier.semantics { contentDescription = "Show the map" }.tap(onClick = onClick) else Modifier)
            .widthIn(max = maxWidth.px)
            .height(88.px)
            .background(Tokens.Button, RoundedCornerShape(Radius.CONTROL.px))
            .padding(horizontal = 20.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(maneuverIcon(turn.maneuver), 40, ink.silver)
        Spacer(Modifier.width(18.px))
        Figures(turn.distanceLabel, bigStyle())
        turn.street?.takeIf { it.isNotBlank() }?.let { street ->
            Spacer(Modifier.width(16.px))
            BasicText(street, style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A bare EXIT (no side in Waze's text) draws as a left-hand slip road: UK exits are on the left, never a right turn. */
internal fun maneuverIcon(m: Maneuver) = when (m) {
    Maneuver.LEFT, Maneuver.SHARP_LEFT -> Icons.TurnLeft
    Maneuver.SLIGHT_LEFT -> Icons.SlightLeft
    Maneuver.RIGHT, Maneuver.SHARP_RIGHT -> Icons.TurnRight
    Maneuver.SLIGHT_RIGHT -> Icons.SlightRight
    Maneuver.EXIT -> Icons.ExitLeft
    Maneuver.U_TURN -> Icons.UTurn
    Maneuver.ROUNDABOUT -> Icons.Roundabout
    Maneuver.ARRIVE -> Icons.Flag
    Maneuver.STRAIGHT, Maneuver.UNKNOWN -> Icons.Straight
}
