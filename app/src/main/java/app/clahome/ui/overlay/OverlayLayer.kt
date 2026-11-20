package app.clahome.ui.overlay

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.CallState
import app.clahome.core.Climate
import app.clahome.core.OverlayEvent
import app.clahome.core.SafetyIssue
import app.clahome.ui.Format
import app.clahome.ui.components.tap
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text

internal class OverlayActions(val answer: () -> Unit, val hangUp: () -> Unit, val dismiss: (String) -> Unit)

/**
 * The one visible overlay (docs/DESIGN.md "Overlays"). Everything sits left of the Waze panel (x < 1168) and
 * only that area is dimmed; the volume pill is the one exception the approved design places at the right edge.
 */
@Composable
internal fun OverlayLayer(event: OverlayEvent?, nowMs: State<Long>, a: OverlayActions) {
    AnimatedContent(
        targetState = event,
        contentKey = { it?.key },
        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
        label = "overlay",
        modifier = Modifier.fillMaxSize(),
    ) { e ->
        Box(Modifier.fillMaxSize()) {
            when (e) {
                is OverlayEvent.Call -> CallCard(e.call, nowMs, a)
                is OverlayEvent.SafetyAlert -> SafetyBanner(e)
                is OverlayEvent.Warning -> WarningBanner(e) { a.dismiss(e.key) }
                is OverlayEvent.ClimateFeedback -> ClimateCard(e.climate)
                is OverlayEvent.VolumeFeedback -> VolumePill(e)
                null -> Unit
            }
        }
    }
}

@Composable
private fun CallCard(call: CallState, nowMs: State<Long>, a: OverlayActions) {
    // Dim only the area left of the Waze panel.
    Box(Modifier.size(Tokens.WAZE_X.px, Tokens.SCREEN_H.px).background(Color(0x80000000)).tap { })
    val (name, number, label) = when (call) {
        is CallState.Ringing -> Triple(call.name, call.number, "Incoming call · Mobile")
        is CallState.Dialing -> Triple(call.name, call.number, "Calling · Mobile")
        is CallState.Active -> Triple(call.name, call.number, "On call · ${Format.duration(nowMs.value - call.sinceMs)}")
        CallState.Idle -> return
    }
    Column(
        Modifier
            .offset(520.px, 48.px)
            .width(640.px)
            .background(Color(0xF718181C), RoundedCornerShape(32.px))
            .border(1.px, Tokens.CardBorder, RoundedCornerShape(32.px))
            .padding(40.px),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(112.px).background(Tokens.Metal, CircleShape), contentAlignment = Alignment.Center) {
            BasicText(Format.initials(name ?: number), style = text(44, FontWeight.Bold, color = Tokens.OnMetal))
        }
        Spacer(Modifier.height(24.px))
        BasicText(label, style = sub(22))
        Spacer(Modifier.height(8.px))
        BasicText(name ?: number ?: "Unknown caller", style = text(48, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (name != null && number != null) {
            Spacer(Modifier.height(6.px))
            BasicText(number, style = sub(24))
        }
        Spacer(Modifier.height(36.px))
        Row(horizontalArrangement = Arrangement.spacedBy(24.px)) {
            if (call is CallState.Ringing) {
                CallAction("Decline", Tokens.Critical, Icons.Close, Modifier.weight(1f), a.hangUp)
                CallAction("Answer", Tokens.Answer, Icons.Phone, Modifier.weight(1f), a.answer)
            } else {
                CallAction("Hang up", Tokens.Critical, Icons.Close, Modifier.weight(1f), a.hangUp)
            }
        }
    }
}

@Composable
private fun CallAction(label: String, color: Color, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.height(110.px).background(color, RoundedCornerShape(28.px)).tap(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, 40, Color.White)
        Spacer(Modifier.width(14.px))
        BasicText(label, style = text(30, FontWeight.Bold, color = Color.White))
    }
}

internal fun issueText(issues: List<SafetyIssue>): String {
    val names = issues.map {
        when (it) {
            SafetyIssue.DOOR_FRONT_LEFT -> "Front left door open"
            SafetyIssue.DOOR_FRONT_RIGHT -> "Driver's door open"
            SafetyIssue.DOOR_REAR_LEFT -> "Rear left door open"
            SafetyIssue.DOOR_REAR_RIGHT -> "Rear right door open"
            SafetyIssue.BOOT -> "Boot open"
            SafetyIssue.BONNET -> "Bonnet open"
            SafetyIssue.SEATBELT -> "Seatbelt not fastened"
            SafetyIssue.HANDBRAKE -> "Handbrake on"
        }
    }
    return if (names.size <= 1) names.firstOrNull().orEmpty() else "${names[0]} + ${names.size - 1} more"
}

/** Dark red banner while moving; stays until fixed, never flashes. */
@Composable
private fun SafetyBanner(e: OverlayEvent.SafetyAlert) {
    val shape = RoundedCornerShape(28.px)
    Row(
        Modifier
            .offset(Tokens.CONTENT_X.px, Tokens.PAD.px)
            .size((1144 - Tokens.CONTENT_X).px, 112.px)
            .clip(shape)
            .background(Tokens.CriticalSurface)
            .border(2.px, Tokens.Critical, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(10.px).fillMaxHeight().background(Tokens.Critical))
        Spacer(Modifier.width(28.px))
        Icon(Icons.Alert, 56, Tokens.Critical)
        Spacer(Modifier.width(24.px))
        Column {
            BasicText(issueText(e.issues), style = text(40, FontWeight.Bold, color = Color.White), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicText("You're moving at ${e.speedKmh} km/h", style = text(24, color = Color(0xFFF2C4C4)))
        }
    }
}

@Composable
private fun WarningBanner(e: OverlayEvent.Warning, onDismiss: () -> Unit) {
    val shape = RoundedCornerShape(28.px)
    Row(
        Modifier
            .offset(Tokens.CONTENT_X.px, Tokens.PAD.px)
            .size((1144 - Tokens.CONTENT_X).px, 112.px)
            .background(Tokens.WarningSurface, shape)
            .border(2.px, Tokens.Warning, shape)
            .padding(start = 32.px, end = 14.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Alert, 48, Tokens.Warning)
        Spacer(Modifier.width(24.px))
        Column(Modifier.weight(1f)) {
            BasicText(e.title, style = text(34, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            e.detail?.let { BasicText(it, style = sub(24), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Box(Modifier.size(84.px).background(Tokens.Button, RoundedCornerShape(24.px)).tap(onClick = onDismiss), contentAlignment = Alignment.Center) {
            Icon(Icons.Close, 36, LocalInk.current.silver)
        }
    }
}

internal fun climateLine(c: Climate): String = listOf(
    if (c.auto) "AUTO" else "Manual",
    if (c.ac) "A/C on" else "A/C off",
    if (c.recirc) "Recirc on" else "Recirc off",
).joinToString(" · ")

/** Read-only climate card over the info column, hidden 4 s after the last change. */
@Composable
private fun ClimateCard(c: Climate) {
    val ink = LocalInk.current
    val shape = RoundedCornerShape(28.px)
    Column(
        Modifier
            .offset(Tokens.CONTENT_X.px, Tokens.PAD.px)
            .size(Tokens.INFO_W.px, Tokens.USABLE_H.px)
            .background(Color(0xFF18181C), shape)
            .border(1.px, Tokens.CardBorder, shape)
            .padding(36.px),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        BasicText("Climate", style = text(26, FontWeight.SemiBold))
        Row(Modifier.fillMaxWidth()) {
            listOf("Left" to c.leftC, "Right" to c.rightC).forEach { (side, t) ->
                Column(Modifier.weight(1f)) {
                    BasicText(side, style = sub(22))
                    BasicText(Format.temp(t) ?: "—", style = text(64))
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Fan, 40, ink.silver)
            Spacer(Modifier.width(20.px))
            // 7 fan steps shown as 5 bars.
            val lit = ((c.fan * 5 + 6) / 7).coerceIn(0, 5)
            Row(horizontalArrangement = Arrangement.spacedBy(8.px), verticalAlignment = Alignment.Bottom) {
                repeat(5) { i ->
                    Box(Modifier.size(14.px, (16 + i * 8).px).background(if (i < lit) ink.silver else Color(0x33FFFFFF), RoundedCornerShape(4.px)))
                }
            }
        }
        BasicText(climateLine(c), style = text(26, color = ink.silver))
    }
}

/** Vertical volume pill at the right edge, hidden 1.5 s after the last change. */
@Composable
private fun VolumePill(e: OverlayEvent.VolumeFeedback) {
    val ink = LocalInk.current
    val fraction = if (e.muted) 0f else e.level.toFloat() / e.max
    val shape = RoundedCornerShape(52.px)
    Column(
        Modifier
            .offset((Tokens.SCREEN_W - Tokens.PAD - 104).px, 110.px)
            .size(104.px, (Tokens.SCREEN_H - 220).px)
            .background(Color(0xF518181C), shape)
            .border(1.px, Tokens.CardBorder, shape)
            .padding(vertical = 28.px),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(if (e.muted) "0" else e.level.toString(), style = text(34, FontWeight.Bold))
        Spacer(Modifier.height(20.px))
        Box(Modifier.width(16.px).weight(1f).clip(RoundedCornerShape(8.px)).background(Color(0x29FFFFFF)), contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(fraction.coerceIn(0f, 1f)).background(Tokens.Metal))
        }
        Spacer(Modifier.height(20.px))
        Icon(if (e.muted) Icons.VolumeMute else Icons.Volume, 36, ink.silver)
    }
}
