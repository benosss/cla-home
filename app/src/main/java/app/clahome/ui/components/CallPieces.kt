package app.clahome.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.clahome.core.CallState
import app.clahome.ui.Format
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.secondaryStyle
import app.clahome.ui.theme.textStyle
import app.clahome.ui.theme.TextRole

/**
 * The caller's initials in a neutral disc. Not metal (DESIGN-v3: metal only means "press here", and this isn't a
 * button). [size] in px.
 */
@Composable
internal fun CallerInitials(nameOrNumber: String?, size: Int) {
    Box(Modifier.size(size.px).background(Tokens.Selected, CircleShape), contentAlignment = Alignment.Center) {
        BasicText(Format.initials(nameOrNumber), style = textStyle(TextRole.TITLE))
    }
}

/** What the call is doing, as the driver says it. The timer is a separate item, never joined with a dot. */
internal fun callStatusLabel(call: CallState): String = when (call) {
    is CallState.Ringing -> "Incoming call"
    is CallState.Dialing -> "Calling…"
    is CallState.Active -> "On call"
    CallState.Idle -> ""
}

/**
 * The call's status line: "Incoming call", "Calling…", or "On call" followed by its own timer (fixed-width figures,
 * so it ticks without jitter). The timer recomposes once a second, not on every 500 ms tick.
 */
@Composable
internal fun CallStatus(call: CallState, nowMs: State<Long>) {
    Row {
        BasicText(callStatusLabel(call), style = secondaryStyle(), modifier = Modifier.alignByBaseline())
        if (call is CallState.Active) {
            val timer by remember(call) { derivedStateOf { Format.duration(nowMs.value - call.sinceMs) } }
            Spacer(Modifier.width(16.px))
            Figures(timer, secondaryStyle(color = LocalInk.current.primary), Modifier.alignByBaseline())
        }
    }
}
