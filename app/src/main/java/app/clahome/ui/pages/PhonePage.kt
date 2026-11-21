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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.CallLogEntry
import app.clahome.core.CallState
import app.clahome.core.NextTurn
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.Format
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.CallStatus
import app.clahome.ui.components.CallerInitials
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.ControlButton
import app.clahome.ui.components.Figures
import app.clahome.ui.components.NextTurnChip
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.is24Hour
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Radius
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.bodyStyle
import app.clahome.ui.theme.px
import app.clahome.ui.theme.secondaryStyle
import app.clahome.ui.theme.titleStyle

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
 * "Open phone" opens the stock BT phone screen full screen, with its dialpad and the whole contacts list: like the
 * other full-screen app UIs only when parked (A12), except during a call, when it is the stock call screen.
 * (Owner question in docs/STATUS.md: keep, or allow it while moving as the car's own phone UI.)
 */
internal fun phoneOpensWhile(moving: Boolean, call: CallState): Boolean = !moving || call.isActive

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
    val canOpen = phoneOpensWhile(m.moving, m.call)
    BindKnobFocus(buttons.size + 1 + calls.size) { i ->
        when {
            i < buttons.size -> if (buttons[i] == "Answer") a.answer() else a.hangUp()
            canOpen -> a.openPhone()
        }
    }
    val openIndex = buttons.size

    Box(Modifier.fillMaxSize()) {
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(LEFT_W.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(88.px), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        BasicText("Phone", style = titleStyle())
                        Spacer(Modifier.height(10.px))
                        BasicText(m.phoneName?.let { "$it connected" } ?: "No phone connected", style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    m.nextTurn?.let { NextTurnChip(it, maxWidth = 400) }
                }
                Spacer(Modifier.weight(1f))
                if (m.call.isActive) ActiveCall(m, a, buttons) else Spacer(Modifier.height(1.px))
                Spacer(Modifier.weight(1f))
                // A plain control, not metal (DESIGN-v3: metal only on play and the active rail item).
                ControlButton(
                    if (canOpen) "Open phone" else "Open phone when parked",
                    Modifier.fillMaxWidth(),
                    icon = if (canOpen) Icons.Phone else Icons.Lock,
                    height = 120,
                    focused = focus.isFocused(openIndex),
                    enabled = canOpen,
                    onClick = a.openPhone,
                )
            }
        }
        val recentX = Tokens.CONTENT_X + LEFT_W + Tokens.GAP
        ClaCard(Modifier.offset(recentX.px, Tokens.PAD.px).size((Tokens.SCREEN_W - Tokens.PAD - recentX).px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                BasicText("Recent calls", style = secondaryStyle())
                Spacer(Modifier.height(12.px))
                if (calls.isEmpty()) BasicText("No calls since the car started", style = bodyStyle(color = LocalInk.current.silver))
                calls.forEachIndexed { i, c -> CallRow(c, focus.isFocused(openIndex + 1 + i), canOpen, a.openPhone) }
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
    Row(verticalAlignment = Alignment.CenterVertically) {
        CallerInitials(name ?: number, 96)
        Spacer(Modifier.width(24.px))
        Column(Modifier.weight(1f)) {
            CallStatus(call, m.nowMs)
            Spacer(Modifier.height(4.px))
            BasicText(name ?: number ?: "Unknown caller", style = titleStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        buttons.forEachIndexed { i, b ->
            if (i > 0) Spacer(Modifier.width(16.px))
            when (b) {
                "Answer" -> CallButton("Answer", Icons.Phone, Tokens.Answer, focus.isFocused(i), a.answer)
                else -> CallButton(b, Icons.Close, Tokens.Critical, focus.isFocused(i), a.hangUp)
            }
        }
    }
}

/** 110 px square with its label under the icon, like the call card's buttons (never colour alone). */
@Composable
private fun CallButton(label: String, icon: ImageVector, color: Color, focused: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.tap(onClick = onClick).focusRing(focused, Radius.CONTROL).size(110.px).background(color, RoundedCornerShape(Radius.CONTROL.px)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, 40, LocalInk.current.primary)
        Spacer(Modifier.height(6.px))
        BasicText(label, style = secondaryStyle(color = LocalInk.current.primary, bold = true), maxLines = 1)
    }
}

@Composable
private fun CallRow(c: CallLogEntry, focused: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val ink = LocalInk.current
    val (icon, color) = when (c.direction) {
        CallLogEntry.Direction.INCOMING -> Icons.PhoneIncoming to ink.silver
        CallLogEntry.Direction.OUTGOING -> Icons.PhoneOutgoing to ink.silver
        CallLogEntry.Direction.MISSED -> Icons.PhoneMissed to Tokens.Critical
    }
    Row(
        Modifier.tap(enabled = enabled, onClick = onClick).focusRing(focused, Radius.CONTROL).fillMaxWidth().height(88.px).padding(horizontal = 8.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, 32, color)
        Spacer(Modifier.width(20.px))
        BasicText(c.name ?: c.number ?: "Unknown caller", style = bodyStyle(bold = true), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(16.px))
        Figures(Format.time(c.atWallMs, is24Hour()), secondaryStyle())
    }
}

