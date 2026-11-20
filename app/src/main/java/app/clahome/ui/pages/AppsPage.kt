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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.HandoffStatus
import app.clahome.core.Packages
import app.clahome.core.SourceHealth
import app.clahome.core.VisualizerMode
import app.clahome.core.WazeDiagnostics
import app.clahome.core.WazeStrategy
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text

internal class AppTile(
    val label: String,
    val icon: ImageVector,
    /** Opens a full-screen app UI: locked while moving. */
    val fullScreen: Boolean,
    val available: Boolean = true,
    val hint: String? = null,
    val onClick: () -> Unit,
)

/** The Apps grid. While moving, full-screen app tiles show a lock and don't open (Waze full screen is allowed). */
@Composable
internal fun AppsPage(tiles: List<AppTile>, moving: Boolean) {
    val focus = LocalKnobFocus.current
    fun enabled(t: AppTile) = t.available && !(moving && t.fullScreen)
    BindKnobFocus(tiles.size) { i -> tiles[i].takeIf(::enabled)?.onClick?.invoke() }
    val cols = 4
    val w = Tokens.SCREEN_W - Tokens.PAD - Tokens.CONTENT_X
    val tileW = (w - (cols - 1) * Tokens.GAP) / cols
    val rows = tiles.chunked(cols)
    val tileH = (Tokens.USABLE_H - (rows.size - 1) * Tokens.GAP) / rows.size
    Column(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px), verticalArrangement = Arrangement.spacedBy(Tokens.GAP.px)) {
        rows.forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Tokens.GAP.px)) {
                row.forEachIndexed { c, t ->
                    val i = r * cols + c
                    Tile(t, enabled(t), locked = moving && t.fullScreen && t.available, focused = focus.isFocused(i), Modifier.size(tileW.px, tileH.px))
                }
            }
        }
    }
}

@Composable
private fun Tile(t: AppTile, enabled: Boolean, locked: Boolean, focused: Boolean, modifier: Modifier) {
    val ink = LocalInk.current
    Box(modifier.focusRing(focused, 28).tap(enabled, t.onClick)) {
        ClaCard(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(t.icon, 96, ink.silver.copy(alpha = if (enabled) 1f else 0.35f))
                Spacer(Modifier.height(20.px))
                BasicText(t.label, style = text(24, FontWeight.SemiBold, color = if (enabled) ink.primary else Tokens.Sub))
                val hint = when {
                    !t.available -> t.hint
                    locked -> "Available when parked"
                    else -> null
                }
                if (hint != null) {
                    Spacer(Modifier.height(6.px))
                    BasicText(hint, style = sub(20))
                }
            }
            if (locked) {
                Box(Modifier.align(Alignment.TopEnd).size(56.px).background(Tokens.Button, RoundedCornerShape(18.px)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Lock, 28, ink.silver)
                }
            }
        }
    }
}

internal class SettingsModel(
    val carHealth: SourceHealth,
    val nowMs: Long,
    val waze: WazeDiagnostics,
    val visualizer: VisualizerMode,
    val handoff: HandoffStatus,
    val canboxVersion: String?,
    val versionName: String,
)

internal class SettingsRow(val label: String, val subtitle: String, val icon: ImageVector, val onClick: () -> Unit)

/** Our settings, plus About/diagnostics (data-source health; nothing secret). */
@Composable
internal fun SettingsPage(rows: List<SettingsRow>, m: SettingsModel, onWazeStrategy: (WazeStrategy) -> Unit) {
    val focus = LocalKnobFocus.current
    val strategies = WazeStrategy.entries
    BindKnobFocus(rows.size + strategies.size) { i -> if (i < rows.size) rows[i].onClick() else onWazeStrategy(strategies[i - rows.size]) }
    val leftW = 720
    Box(Modifier.fillMaxSize()) {
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(leftW.px, Tokens.USABLE_H.px), padding = 24) {
            Column {
                BasicText("Settings", style = text(30, FontWeight.SemiBold), modifier = Modifier.padding(start = 8.px, top = 8.px, bottom = 12.px))
                rows.forEachIndexed { i, r -> RowItem(r, focus.isFocused(i)) }
            }
        }
        val rightX = Tokens.CONTENT_X + leftW + Tokens.GAP
        ClaCard(Modifier.offset(rightX.px, Tokens.PAD.px).size((Tokens.SCREEN_W - Tokens.PAD - rightX).px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                BasicText("About and diagnostics", style = text(30, FontWeight.SemiBold))
                Spacer(Modifier.height(20.px))
                val h = m.carHealth
                val age = h.lastFrameAtMs?.let { "${((m.nowMs - it) / 1000).coerceAtLeast(0)} s ago" } ?: "never"
                Diag("Car data (${h.source})", "${h.status.name.lowercase()} · last frame $age · restarts ${h.restarts}")
                Diag("CAN box", m.canboxVersion ?: "unknown")
                Diag("Waze panel", "${m.waze.active?.name ?: "starting"} (preferred ${m.waze.preferred.name})" + (m.waze.lastError?.let { " · $it" } ?: ""))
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
                                .focusRing(focus.isFocused(rows.size + i), 24)
                                .height(80.px)
                                .weight(1f)
                                .background(if (active) Tokens.Metal else androidx.compose.ui.graphics.SolidColor(Tokens.Button), RoundedCornerShape(24.px))
                                .tap { onWazeStrategy(s) },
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

private fun strategyLabel(s: WazeStrategy) = when (s) {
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
        BasicText(label, style = sub(22), modifier = Modifier.width(260.px))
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
            BasicText(r.subtitle, style = sub(20))
        }
    }
}

internal class SpotifyAccountModel(val configured: Boolean, val signedIn: Boolean, val status: HandoffStatus, val moving: Boolean)

internal class SpotifyAccountActions(val signIn: () -> Unit, val signOut: () -> Unit, val handoffNow: () -> Unit)

@Composable
internal fun SpotifyAccountPage(m: SpotifyAccountModel, a: SpotifyAccountActions) {
    val focus = LocalKnobFocus.current
    val buttons = buildList {
        if (m.configured && !m.signedIn) add(Triple("Sign in", !m.moving, a.signIn))
        if (m.signedIn) add(Triple("Continue from phone now", true, a.handoffNow))
        if (m.signedIn) add(Triple("Sign out", true, a.signOut))
    }
    BindKnobFocus(buttons.size) { i -> buttons[i].takeIf { it.second }?.third?.invoke() }
    ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(1000.px, Tokens.USABLE_H.px)) {
        Column(Modifier.fillMaxHeight()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Spotify, 56, Tokens.SpotifyGreen)
                Spacer(Modifier.width(20.px))
                BasicText("Spotify account", style = text(34, FontWeight.SemiBold))
            }
            Spacer(Modifier.height(28.px))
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
                    Box(
                        Modifier
                            .focusRing(focus.isFocused(i), 24)
                            .height(88.px)
                            .background(if (i == 0) Tokens.Metal else androidx.compose.ui.graphics.SolidColor(Tokens.Button), RoundedCornerShape(24.px))
                            .tap(enabled, onClick)
                            .padding(horizontal = 36.px),
                        contentAlignment = Alignment.Center,
                    ) {
                        val color = if (i == 0) Tokens.OnMetal else LocalInk.current.primary
                        BasicText(label, style = text(26, FontWeight.SemiBold, color = color.copy(alpha = if (enabled) 1f else 0.4f)))
                    }
                }
            }
        }
    }
}

/** Packages the Apps page offers, in order. */
internal val APP_PACKAGES = listOf(Packages.WAZE, Packages.SPOTIFY, Packages.YT_MUSIC, Packages.ZLINK, Packages.GOOGLE_MAPS, Packages.PLAY_STORE)
