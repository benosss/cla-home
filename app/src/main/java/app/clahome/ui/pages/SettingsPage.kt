package app.clahome.ui.pages

import androidx.compose.foundation.background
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.HandoffStatus
import app.clahome.core.NextTurn
import app.clahome.core.RelayState
import app.clahome.core.RelayStatus
import app.clahome.core.SharedRoute
import app.clahome.core.SourceHealth
import app.clahome.core.VisualizerMode
import app.clahome.core.WazeDiagnostics
import app.clahome.core.WazeStrategy
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.NextTurnChip
import app.clahome.ui.components.QrCode
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text

internal class SettingsModel(
    val carHealth: SourceHealth,
    val nowMs: Long,
    val waze: WazeDiagnostics,
    val visualizer: VisualizerMode,
    val handoff: HandoffStatus,
    val canboxVersion: String?,
    val versionName: String,
    val sendToCar: SendToCarModel = SendToCarModel(),
    val nextTurn: NextTurn? = null,
)

/**
 * The Send to CLA section (REQUIREMENTS C6). [publishUrl] is SECRET (it contains the ntfy topic): it is only
 * ever drawn as the QR code, after the owner asks for it while parked, and never shown as text or logged.
 */
internal class SendToCarModel(
    val status: RelayStatus = RelayStatus(),
    val publishUrl: String? = null,
    val lastRoute: SharedRoute? = null,
    val revealed: Boolean = false,
    val moving: Boolean = false,
)

internal class SettingsActions(
    val onWazeStrategy: (WazeStrategy) -> Unit,
    val revealSetupCode: () -> Unit,
    val hideSetupCode: () -> Unit,
)

internal class SettingsRow(val label: String, val subtitle: String, val icon: ImageVector, val onClick: () -> Unit)

private const val SETTINGS_W = 600
private const val SEND_W = 480
private val SEND_X = Tokens.CONTENT_X + SETTINGS_W + Tokens.GAP
private val ABOUT_X = SEND_X + SEND_W + Tokens.GAP
private val ABOUT_W = Tokens.SCREEN_W - Tokens.PAD - ABOUT_X

/** Relay state as the owner reads it, and its status colour. */
internal fun relayText(s: RelayState): Pair<String, Color> = when (s) {
    RelayState.DISABLED -> "Not set up in this build" to Tokens.Sub
    RelayState.CONNECTING -> "Connecting…" to Tokens.Warning
    RelayState.LISTENING -> "Listening for routes" to Tokens.Ok
    RelayState.OFFLINE -> "Offline, retrying" to Tokens.Warning
    RelayState.PAUSED -> "Paused while the screen is off" to Tokens.Sub
}

/** "just now", "5 min ago", "2 h ago". */
internal fun ago(nowMs: Long, atMs: Long): String {
    val s = ((nowMs - atMs) / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60} min ago"
        else -> "${s / 3600} h ago"
    }
}

/**
 * Removes the secret topic from a relay error before it is shown: any occurrence of the publish URL or its
 * last path segment (the topic) becomes "…".
 */
internal fun redactTopic(text: String, publishUrl: String?): String {
    if (publishUrl.isNullOrEmpty()) return text
    var out = text.replace(publishUrl, "…")
    val topic = publishUrl.trimEnd('/').substringAfterLast('/')
    if (topic.length >= 8) out = out.replace(topic, "…")
    return out
}

/** Our settings, the Send to CLA setup, and About/diagnostics (data-source health; nothing secret). */
@Composable
internal fun SettingsPage(rows: List<SettingsRow>, m: SettingsModel, a: SettingsActions) {
    val focus = LocalKnobFocus.current
    val strategies = WazeStrategy.entries
    val send = m.sendToCar
    val canReveal = send.publishUrl != null && !send.moving
    // Knob order: settings rows, the setup-code button (when it can be used), the Waze strategies.
    val revealSlot = if (send.publishUrl != null) 1 else 0
    BindKnobFocus(rows.size + revealSlot + strategies.size) { i ->
        when {
            i < rows.size -> rows[i].onClick()
            i < rows.size + revealSlot -> if (send.revealed) a.hideSetupCode() else if (canReveal) a.revealSetupCode()
            else -> a.onWazeStrategy(strategies[i - rows.size - revealSlot])
        }
    }
    Box(Modifier.fillMaxSize()) {
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(SETTINGS_W.px, Tokens.USABLE_H.px), padding = 24) {
            Column {
                Row(Modifier.fillMaxWidth().height(88.px).padding(start = 8.px), verticalAlignment = Alignment.CenterVertically) {
                    BasicText("Settings", style = text(30, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    m.nextTurn?.let { NextTurnChip(it, maxWidth = 380) }
                }
                Spacer(Modifier.height(8.px))
                rows.forEachIndexed { i, r -> RowItem(r, focus.isFocused(i)) }
            }
        }
        SendToCarCard(send, m.nowMs, focus.isFocused(rows.size), a, Modifier.offset(SEND_X.px, Tokens.PAD.px).size(SEND_W.px, Tokens.USABLE_H.px))
        ClaCard(Modifier.offset(ABOUT_X.px, Tokens.PAD.px).size(ABOUT_W.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                BasicText("About and diagnostics", style = text(30, FontWeight.SemiBold))
                Spacer(Modifier.height(16.px))
                val h = m.carHealth
                val age = h.lastFrameAtMs?.let { ago(m.nowMs, it) } ?: "never"
                Diag("Car data", "${h.source} · ${h.status.name.lowercase()} · last frame $age · restarts ${h.restarts}")
                Diag("CAN box", m.canboxVersion ?: "unknown")
                Diag("Waze panel", "${m.waze.active?.let(::strategyLabel) ?: "starting"} (preferred ${strategyLabel(m.waze.preferred)})" + (m.waze.lastError?.let { " · $it" } ?: ""))
                Diag("Visualizer", m.visualizer.name.lowercase())
                Diag("Spotify handoff", handoffText(m.handoff))
                Diag("Version", m.versionName)
                Spacer(Modifier.weight(1f))
                BasicText("Waze panel strategy", style = sub(22))
                Spacer(Modifier.height(12.px))
                Row(horizontalArrangement = Arrangement.spacedBy(16.px)) {
                    strategies.forEachIndexed { i, s ->
                        val active = m.waze.preferred == s
                        Box(
                            Modifier
                                .focusRing(focus.isFocused(rows.size + revealSlot + i), 24)
                                .height(80.px)
                                .weight(1f)
                                .background(if (active) LocalInk.current.metal else SolidColor(Tokens.Button), RoundedCornerShape(24.px))
                                .tap { a.onWazeStrategy(s) },
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText(strategyLabel(s), style = text(22, FontWeight.SemiBold, color = if (active) Tokens.OnMetal else LocalInk.current.primary))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SendToCarCard(m: SendToCarModel, nowMs: Long, focused: Boolean, a: SettingsActions, modifier: Modifier) {
    val ink = LocalInk.current
    ClaCard(modifier) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.Start) {
            BasicText("Send to CLA", style = text(30, FontWeight.SemiBold))
            Spacer(Modifier.height(16.px))
            val (label, color) = relayText(if (m.publishUrl == null) RelayState.DISABLED else m.status.state)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.px).background(color, CircleShape))
                Spacer(Modifier.width(12.px))
                BasicText(label, style = text(24), maxLines = 1)
            }
            Spacer(Modifier.height(8.px))
            val detail = when {
                m.publishUrl == null -> "Add the ntfy topic file and rebuild to turn it on."
                m.status.state == RelayState.OFFLINE && m.status.lastError != null -> redactTopic(m.status.lastError!!, m.publishUrl)
                m.lastRoute != null -> "Last route ${ago(nowMs, m.lastRoute.receivedAtMs)} · ${m.lastRoute.label}"
                m.status.lastMessageAtMs != null -> "Last message ${ago(nowMs, m.status.lastMessageAtMs!!)}"
                else -> "Share a Waze link or a place on the iPhone"
            }
            BasicText(detail, style = sub(22), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (m.publishUrl == null) return@Column
            Spacer(Modifier.weight(1f))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (m.revealed) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        QrCode(m.publishUrl, 280)
                        Spacer(Modifier.height(16.px))
                        SmallPill("Hide", focused, a.hideSetupCode)
                    }
                } else {
                    Column(
                        Modifier.size(280.px, 356.px).background(Tokens.Button, RoundedCornerShape(24.px)).padding(24.px),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(Icons.QrCode, 72, ink.silver.copy(alpha = if (m.moving) 0.4f else 0.8f))
                        Spacer(Modifier.height(24.px))
                        Box(
                            Modifier
                                .focusRing(focused, 24)
                                .fillMaxWidth()
                                .height(80.px)
                                .background(if (m.moving) SolidColor(Tokens.Button) else ink.metal, RoundedCornerShape(24.px))
                                .tap(enabled = !m.moving, onClick = a.revealSetupCode),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText("Show setup code", style = text(24, FontWeight.SemiBold, color = if (m.moving) Tokens.Sub else Tokens.OnMetal))
                        }
                        Spacer(Modifier.height(16.px))
                        BasicText(if (m.moving) "When parked" else "Hides after a minute", style = sub(20))
                    }
                }
            }
            Spacer(Modifier.height(20.px))
            BasicText("Scan it with the iPhone camera to set up the Share-sheet shortcut.", style = sub(22), maxLines = 2)
        }
    }
}

@Composable
private fun SmallPill(label: String, focused: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.focusRing(focused, 24).height(80.px).width(160.px).background(Tokens.Button, RoundedCornerShape(24.px)).tap(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = text(24, FontWeight.SemiBold))
    }
}

internal fun strategyLabel(s: WazeStrategy) = when (s) {
    WazeStrategy.ACTIVITY_VIEW -> "Embedded"
    WazeStrategy.FREEFORM -> "Window"
    WazeStrategy.TILE -> "Tile"
}

internal fun handoffText(s: HandoffStatus): String = when (s) {
    HandoffStatus.Idle -> "ready"
    HandoffStatus.NotConfigured -> "not set up in this build"
    HandoffStatus.SignedOut -> "signed out"
    is HandoffStatus.InProgress -> "working (${s.reason.name.lowercase()})"
    is HandoffStatus.Transferred -> "moved to ${s.deviceName}"
    is HandoffStatus.Skipped -> s.why
    is HandoffStatus.BackingOff -> "rate limited, retrying later"
    is HandoffStatus.Failed -> s.why
}

@Composable
private fun Diag(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.px)) {
        BasicText(label, style = sub(22), modifier = Modifier.width(200.px))
        BasicText(value, style = text(22), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RowItem(r: SettingsRow, focused: Boolean) {
    val ink = LocalInk.current
    Row(
        Modifier.focusRing(focused, 20).fillMaxWidth().height(96.px).tap(onClick = r.onClick).padding(horizontal = 8.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(60.px).background(Tokens.Button, RoundedCornerShape(18.px)), contentAlignment = Alignment.Center) {
            Icon(r.icon, 30, ink.silver)
        }
        Spacer(Modifier.width(20.px))
        Column {
            BasicText(r.label, style = text(24, FontWeight.SemiBold))
            Spacer(Modifier.height(4.px))
            BasicText(r.subtitle, style = sub(20), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal class SpotifyAccountModel(
    val configured: Boolean,
    val signedIn: Boolean,
    val status: HandoffStatus,
    val moving: Boolean,
    val nextTurn: NextTurn? = null,
)

internal class SpotifyAccountActions(val signIn: () -> Unit, val signOut: () -> Unit, val handoffNow: () -> Unit)

/** Spotify sign-in for the handoff (D4). Sign-in needs the keyboard, so it is only offered when parked (A12). */
@Composable
internal fun SpotifyAccountPage(m: SpotifyAccountModel, a: SpotifyAccountActions) {
    val focus = LocalKnobFocus.current
    val buttons = buildList {
        if (m.configured && !m.signedIn) add(Triple("Sign in", !m.moving, a.signIn))
        if (m.signedIn) add(Triple("Continue from phone now", true, a.handoffNow))
        if (m.signedIn) add(Triple("Sign out", true, a.signOut))
    }
    BindKnobFocus(buttons.size) { i -> buttons[i].takeIf { it.second }?.third?.invoke() }
    // In a Box: the page root gets tight full-screen constraints, which would override the card's size.
    Box(Modifier.fillMaxSize()) {
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(1000.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxHeight()) {
                Row(Modifier.fillMaxWidth().height(88.px), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Spotify, 56, Tokens.SpotifyGreen)
                    Spacer(Modifier.width(20.px))
                    BasicText("Spotify account", style = text(34, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    m.nextTurn?.let { NextTurnChip(it, maxWidth = 420) }
                }
                Spacer(Modifier.height(20.px))
                val status = when {
                    !m.configured -> "Spotify isn't set up in this build (no client id)."
                    !m.signedIn -> "Sign in once so music you play on your iPhone moves to the car when you get in."
                    else -> "Signed in. Handoff: ${handoffText(m.status)}"
                }
                BasicText(status, style = text(26), maxLines = 3)
                if (m.moving && m.configured && !m.signedIn) {
                    Spacer(Modifier.height(12.px))
                    BasicText("Sign in when parked (it needs the keyboard).", style = sub(22))
                }
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(24.px)) {
                    buttons.forEachIndexed { i, (label, enabled, onClick) ->
                        val metal = i == 0 && enabled
                        Box(
                            Modifier
                                .focusRing(focus.isFocused(i), 24)
                                .height(88.px)
                                .background(if (metal) LocalInk.current.metal else SolidColor(Tokens.Button), RoundedCornerShape(24.px))
                                .tap(enabled, onClick = onClick)
                                .padding(horizontal = 36.px),
                            contentAlignment = Alignment.Center,
                        ) {
                            val color = if (metal) Tokens.OnMetal else if (enabled) LocalInk.current.primary else Tokens.Sub
                            BasicText(label, style = text(26, FontWeight.SemiBold, color = color))
                        }
                    }
                }
            }
        }
    }
}
