package app.clahome.ui.pages

import androidx.compose.foundation.background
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
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.CallLogEntry
import app.clahome.core.CallState
import app.clahome.core.NextTurn
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.Format
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.NextTurnChip
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.is24Hour
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text

internal class PhoneModel(
    val call: CallState,
    val recent: List<CallLogEntry>,
    val phoneName: String?,
    val nowMs: State<Long>,
    val moving: Boolean,
    val nextTurn: NextTurn? = null,
)

internal class PhoneActions(val openPhone: () -> Unit, val answer: () -> Unit, val hangUp: () -> Unit)

private const val LEFT_W = 720

/** The Phone page shows at most this many recent calls (DESIGN: last 6; A12: lists ≤ 6 rows). */
internal const val MAX_LIST_ROWS = 6

/** Knob-focusable call buttons for [call], left to right: Answer is on the right (driver's side, RHD). */
internal fun callButtons(call: CallState): List<String> = when (call) {
    is CallState.Ringing -> listOf("Decline", "Answer")
    is CallState.Dialing, is CallState.Active -> listOf("Hang up")
    CallState.Idle -> emptyList()
}

/**
 * Phone page (DESIGN "Phone page"): the stock BT phone UI behind "Open phone", the call in progress with its
 * buttons (this page replaces the call overlay), and the recent calls of this trip. Knob order: the call
 * buttons, Open phone, then the recent calls.
 */
@Composable
internal fun PhonePage(m: PhoneModel, a: PhoneActions) {
    val focus = LocalKnobFocus.current
    val calls = m.recent.take(MAX_LIST_ROWS)
    val buttons = callButtons(m.call)
    BindKnobFocus(buttons.size + 1 + calls.size) { i ->
        when {
            i < buttons.size -> if (buttons[i] == "Answer") a.answer() else a.hangUp()
            else -> a.openPhone()
        }
    }
    val openIndex = buttons.size

    Box(Modifier.fillMaxSize()) {
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(LEFT_W.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(88.px), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        BasicText("Phone", style = text(30, FontWeight.SemiBold))
                        Spacer(Modifier.height(10.px))
                        BasicText(m.phoneName?.let { "Connected: $it" } ?: "No phone connected", style = sub(24), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    m.nextTurn?.let { NextTurnChip(it, maxWidth = 400) }
                }
                Spacer(Modifier.weight(1f))
                if (m.call.isActive) ActiveCall(m, a, buttons) else Spacer(Modifier.height(1.px))
                Spacer(Modifier.weight(1f))
                Row(
                    Modifier
                        .focusRing(focus.isFocused(openIndex), 28)
                        .fillMaxWidth()
                        .height(120.px)
                        .background(LocalInk.current.metal, RoundedCornerShape(28.px))
                        .tap(onClick = a.openPhone),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Phone, 40, Tokens.OnMetal)
                    Spacer(Modifier.width(18.px))
                    BasicText("Open phone", style = text(34, FontWeight.SemiBold, color = Tokens.OnMetal))
                }
            }
        }
        val recentX = Tokens.CONTENT_X + LEFT_W + Tokens.GAP
        ClaCard(Modifier.offset(recentX.px, Tokens.PAD.px).size((Tokens.SCREEN_W - Tokens.PAD - recentX).px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                BasicText("Recent calls", style = sub(22))
                Spacer(Modifier.height(16.px))
                if (calls.isEmpty()) BasicText("No calls since the car started", style = sub(24))
                calls.forEachIndexed { i, c -> CallRow(c, focus.isFocused(openIndex + 1 + i), a.openPhone) }
            }
        }
    }
}

@Composable
private fun ActiveCall(m: PhoneModel, a: PhoneActions, buttons: List<String>) {
    val focus = LocalKnobFocus.current
    val call = m.call
    val (name, number) = when (call) {
        is CallState.Ringing -> call.name to call.number
        is CallState.Dialing -> call.name to call.number
        is CallState.Active -> call.name to call.number
        CallState.Idle -> return
    }
    // The timer recomposes this label once a second, not on every 500 ms tick.
    val label by remember(call) {
        derivedStateOf {
            when (call) {
                is CallState.Ringing -> "Incoming call"
                is CallState.Dialing -> "Calling…"
                is CallState.Active -> "On call · ${Format.duration(m.nowMs.value - call.sinceMs)}"
                CallState.Idle -> ""
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(96.px).background(LocalInk.current.metal, CircleShape), contentAlignment = Alignment.Center) {
            BasicText(Format.initials(name ?: number), style = text(36, FontWeight.Bold, color = Tokens.OnMetal))
        }
        Spacer(Modifier.width(24.px))
        Column(Modifier.weight(1f)) {
            BasicText(label, style = sub(22))
            BasicText(name ?: number ?: "Unknown", style = text(40, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        buttons.forEachIndexed { i, b ->
            if (i > 0) Spacer(Modifier.width(16.px))
            when (b) {
                "Answer" -> CallButton(Icons.Phone, Tokens.Answer, focus.isFocused(i), a.answer)
                else -> CallButton(Icons.Close, Tokens.Critical, focus.isFocused(i), a.hangUp)
            }
        }
    }
}

@Composable
private fun CallButton(icon: ImageVector, color: Color, focused: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.focusRing(focused, 28).size(110.px).background(color, RoundedCornerShape(28.px)).tap(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, 44, LocalInk.current.primary)
    }
}

@Composable
private fun CallRow(c: CallLogEntry, focused: Boolean, onClick: () -> Unit) {
    val ink = LocalInk.current
    val (icon, color) = when (c.direction) {
        CallLogEntry.Direction.INCOMING -> Icons.PhoneIncoming to ink.silver
        CallLogEntry.Direction.OUTGOING -> Icons.PhoneOutgoing to ink.silver
        CallLogEntry.Direction.MISSED -> Icons.PhoneMissed to Tokens.Critical
    }
    Row(
        Modifier.focusRing(focused, 20).fillMaxWidth().height(88.px).tap(onClick = onClick).padding(horizontal = 8.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, 32, color)
        Spacer(Modifier.width(20.px))
        BasicText(c.name ?: c.number ?: "Unknown", style = text(26, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        BasicText(Format.time(c.atWallMs, is24Hour()), style = sub(22))
    }
}
