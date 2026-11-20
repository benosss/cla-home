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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.Maneuver
import app.clahome.core.NextTurn
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text

/**
 * Waze's next turn on the pages other than Home (REQUIREMENTS C3; DESIGN "Up next"): 88 tall, turn icon 40,
 * distance 36/700, street 22. Read-only: Waze itself keeps navigating in the background.
 */
@Composable
fun NextTurnChip(turn: NextTurn, modifier: Modifier = Modifier, maxWidth: Int = 520) {
    val ink = LocalInk.current
    Row(
        modifier
            .widthIn(max = maxWidth.px)
            .height(88.px)
            .background(Tokens.Button, RoundedCornerShape(24.px))
            .padding(horizontal = 20.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(maneuverIcon(turn.maneuver), 40, ink.silver)
        Spacer(Modifier.width(18.px))
        BasicText(turn.distanceLabel, style = text(36, FontWeight.Bold), maxLines = 1)
        turn.street?.takeIf { it.isNotBlank() }?.let { street ->
            Spacer(Modifier.width(16.px))
            BasicText(street, style = sub(22), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal fun maneuverIcon(m: Maneuver) = when (m) {
    Maneuver.LEFT, Maneuver.SHARP_LEFT, Maneuver.SLIGHT_LEFT -> Icons.TurnLeft
    Maneuver.RIGHT, Maneuver.SHARP_RIGHT, Maneuver.SLIGHT_RIGHT, Maneuver.EXIT -> Icons.TurnRight
    Maneuver.U_TURN -> Icons.UTurn
    Maneuver.ROUNDABOUT -> Icons.Roundabout
    Maneuver.ARRIVE -> Icons.Flag
    Maneuver.STRAIGHT, Maneuver.UNKNOWN -> Icons.Straight
}
