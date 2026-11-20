package app.clahome.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.Maneuver
import app.clahome.core.MediaColors
import app.clahome.core.MediaState
import app.clahome.core.NextTurn
import app.clahome.core.Packages
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.Format
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.IconTile
import app.clahome.ui.components.MetalCircle
import app.clahome.ui.components.ProgressBar
import app.clahome.ui.components.VisualizerBars
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.home.appColor
import app.clahome.ui.home.songTint
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import kotlin.math.min

internal class MediaModel(
    val media: MediaState?,
    val nextTurn: NextTurn?,
    val moving: Boolean,
    val nowMs: State<Long>,
    val levels: State<FloatArray>,
    val speedKmh: State<Int>,
    val night: Boolean,
)

internal class MediaActions(
    val openApp: (String) -> Unit,
    val openRadio: () -> Unit,
    val openBtMusic: () -> Unit,
    val prev: () -> Unit,
    val playPause: () -> Unit,
    val next: () -> Unit,
    val seekTo: (Long) -> Unit,
    val shuffle: () -> Unit,
    val repeat: () -> Unit,
    val like: () -> Unit,
)

private const val SOURCES_W = 360
private const val NOW_W = 840
private val NOW_X = Tokens.CONTENT_X + SOURCES_W + Tokens.GAP
private val NEXT_X = NOW_X + NOW_W + Tokens.GAP
private val NEXT_W = Tokens.SCREEN_W - Tokens.PAD - NEXT_X

@Composable
internal fun MediaPage(m: MediaModel, a: MediaActions) {
    val focus = LocalKnobFocus.current
    val sources = listOf(
        Source("Spotify", sourceSubtitle(m.media, Packages.SPOTIFY), Icons.Spotify, m.media?.appPackage == Packages.SPOTIFY) { a.openApp(Packages.SPOTIFY) },
        Source("YT Music", sourceSubtitle(m.media, Packages.YT_MUSIC), Icons.Youtube, m.media?.appPackage == Packages.YT_MUSIC) { a.openApp(Packages.YT_MUSIC) },
        Source("Car radio", "Audio 20 screen", Icons.Radio, false, a.openRadio),
        Source("Bluetooth", "Phone audio", Icons.Bluetooth, false, a.openBtMusic),
    )
    val transport = listOf(a.prev, a.playPause, a.next)
    BindKnobFocus(sources.size + transport.size) { i -> if (i < sources.size) sources[i].onClick() else transport[i - sources.size]() }

    Box(Modifier.fillMaxSize()) {
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(SOURCES_W.px, Tokens.USABLE_H.px), padding = 24) {
            Column {
                BasicText("Sources", style = sub(22), modifier = Modifier.padding(start = 8.px, top = 8.px))
                Spacer(Modifier.height(16.px))
                sources.forEachIndexed { i, s -> SourceRow(s, focus.isFocused(i)) }
            }
        }
        NowPlayingCard(m, a, Modifier.offset(NOW_X.px, Tokens.PAD.px).size(NOW_W.px, Tokens.USABLE_H.px), focusBase = sources.size)
        UpNextCard(m, Modifier.offset(NEXT_X.px, Tokens.PAD.px).size(NEXT_W.px, Tokens.USABLE_H.px))
    }
}

private class Source(
    val label: String,
    val subtitle: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val active: Boolean,
    val onClick: () -> Unit,
)

private fun sourceSubtitle(media: MediaState?, pkg: String) = when {
    media?.appPackage == pkg && media.isPlaying -> "Playing"
    media?.appPackage == pkg -> "Paused"
    else -> "Open"
}

@Composable
private fun SourceRow(s: Source, focused: Boolean) {
    val ink = LocalInk.current
    Row(
        Modifier
            .focusRing(focused, 20)
            .fillMaxWidth()
            .height(100.px)
            .tap(onClick = s.onClick)
            .padding(horizontal = 8.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(s.icon, size = 60, iconSize = 30, radius = 18, active = s.active, background = Tokens.Button, tint = ink.silver)
        Spacer(Modifier.width(20.px))
        Column {
            BasicText(s.label, style = text(24, FontWeight.SemiBold))
            Spacer(Modifier.height(4.px))
            BasicText(s.subtitle, style = sub(20))
        }
    }
}

@Composable
private fun NowPlayingCard(m: MediaModel, a: MediaActions, modifier: Modifier, focusBase: Int) {
    val ink = LocalInk.current
    val focus = LocalKnobFocus.current
    val media = m.media
    val colors = media?.colors ?: MediaColors.Neutral
    val c1 = animateColorAsState(colors.c1, tween(1_500), label = "np-c1")
    val c2 = animateColorAsState(colors.c2, tween(1_500), label = "np-c2")
    val shape = RoundedCornerShape(28.px)
    Box(modifier.songTint(c1, c2, 28f).border(1.px, Color(0x1AFFFFFF), shape).padding(32.px)) {
        if (media == null) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(Icons.Music, 72, ink.silver.copy(alpha = 0.5f))
                Spacer(Modifier.height(24.px))
                BasicText("Nothing playing", style = text(44, FontWeight.SemiBold))
                Spacer(Modifier.height(10.px))
                BasicText("Pick a source on the left", style = sub(24))
            }
            return@Box
        }
        Column(Modifier.fillMaxSize()) {
            Row {
                val artShape = RoundedCornerShape(24.px)
                Box(Modifier.size(300.px).clip(artShape).background(Color(0xFF1A1A1F)), contentAlignment = Alignment.Center) {
                    val art = media.art
                    if (art != null) {
                        Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = if (m.night) 0.7f else 1f)
                    } else {
                        Icon(Icons.Music, 80, ink.silver.copy(alpha = 0.35f))
                    }
                }
                Spacer(Modifier.width(36.px))
                Column(Modifier.weight(1f).height(300.px)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.px).background(appColor(media.appPackage), RoundedCornerShape(5.px)))
                        Spacer(Modifier.width(10.px))
                        val handoff by remember(media) { derivedStateOf { media.showsHandoffNotice(m.nowMs.value) } }
                        BasicText(if (handoff) "Continued from iPhone" else media.appLabel, style = sub(22))
                    }
                    Spacer(Modifier.height(24.px))
                    BasicText(media.title, style = text(52, FontWeight.Bold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(10.px))
                    BasicText(media.artist.orEmpty(), style = sub(26), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(6.px))
                    BasicText(media.album.orEmpty(), style = sub(20), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.weight(1f))
                    if (media.liked != null) {
                        IconTile(Icons.Heart, size = 80, iconSize = 36, radius = 24, background = Tokens.Button, tint = ink.silver, onClick = a.like)
                    }
                }
            }
            Spacer(Modifier.height(28.px))
            val energy = remember { derivedStateOf { 0.45f + 0.55f * min(1f, m.speedKmh.value / 100f) } }
            VisualizerBars(m.levels, bars = 64, barWidth = 8, maxHeight = 84, energy = energy, c1 = c1, c2 = c2)
            Spacer(Modifier.height(24.px))
            val now = m.nowMs
            val fraction = { if (media.durationMs > 0) media.positionAt(now.value).toFloat() / media.durationMs else 0f }
            // Seeking only when parked.
            val seek = if (!m.moving && media.durationMs > 0) {
                Modifier.pointerInput(media.durationMs) {
                    detectTapGestures { o -> a.seekTo((o.x / size.width * media.durationMs).toLong()) }
                }
            } else Modifier
            ProgressBar(fraction, ink.silver, thumb = 16, modifier = seek)
            Spacer(Modifier.height(10.px))
            Row(Modifier.fillMaxWidth()) {
                val pos by remember(media) { derivedStateOf { media.positionAt(now.value) / 1000 } }
                BasicText(Format.duration(pos * 1000), style = sub(22))
                Spacer(Modifier.weight(1f))
                BasicText(if (media.durationMs > 0) Format.duration(media.durationMs) else "Live", style = sub(22))
            }
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(64.px, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconTile(Icons.Shuffle, size = 80, iconSize = 30, radius = 40, tint = ink.silver, enabled = media.shuffle != null, onClick = a.shuffle)
                IconTile(Icons.SkipBack, size = 88, iconSize = 42, radius = 44, tint = ink.silver, focused = focus.isFocused(focusBase), onClick = a.prev)
                MetalCircle(96, if (media.isPlaying) Icons.Pause else Icons.Play, 40, focused = focus.isFocused(focusBase + 1), onClick = a.playPause)
                IconTile(Icons.SkipForward, size = 88, iconSize = 42, radius = 44, tint = ink.silver, focused = focus.isFocused(focusBase + 2), onClick = a.next)
                IconTile(Icons.Repeat, size = 80, iconSize = 30, radius = 40, tint = ink.silver, enabled = media.repeat != null, onClick = a.repeat)
            }
        }
    }
}

@Composable
private fun UpNextCard(m: MediaModel, modifier: Modifier) {
    val ink = LocalInk.current
    ClaCard(modifier, padding = 28) {
        Column(Modifier.fillMaxSize()) {
            m.nextTurn?.let { turn ->
                Row(
                    Modifier.fillMaxWidth().height(88.px).background(Tokens.Button, RoundedCornerShape(24.px)).padding(horizontal = 20.px),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(maneuverIcon(turn.maneuver), 40, ink.silver)
                    Spacer(Modifier.width(18.px))
                    BasicText(turn.distanceLabel, style = text(36, FontWeight.Bold))
                    Spacer(Modifier.width(16.px))
                    BasicText(turn.street.orEmpty(), style = sub(22), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(28.px))
            }
            BasicText("Up next", style = sub(22))
            Spacer(Modifier.height(16.px))
            val queue = m.media?.queue.orEmpty().take(4)
            if (queue.isEmpty()) {
                BasicText("The app doesn't share its queue", style = sub(22))
            }
            queue.forEach { item ->
                Row(Modifier.fillMaxWidth().height(84.px), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(64.px).clip(RoundedCornerShape(12.px)).background(Color(0xFF1A1A1F)), contentAlignment = Alignment.Center) {
                        val art = item.art
                        if (art != null) Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Icon(Icons.Music, 28, ink.silver.copy(alpha = 0.35f))
                    }
                    Spacer(Modifier.width(18.px))
                    Column {
                        BasicText(item.title, style = text(22, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.px))
                        BasicText(item.artist.orEmpty(), style = sub(20), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

internal fun maneuverIcon(m: Maneuver) = when (m) {
    Maneuver.LEFT, Maneuver.SHARP_LEFT, Maneuver.SLIGHT_LEFT -> Icons.TurnLeft
    Maneuver.RIGHT, Maneuver.SHARP_RIGHT, Maneuver.SLIGHT_RIGHT, Maneuver.EXIT -> Icons.TurnRight
    Maneuver.U_TURN, Maneuver.ROUNDABOUT -> Icons.UTurn
    Maneuver.ARRIVE -> Icons.Flag
    Maneuver.STRAIGHT, Maneuver.UNKNOWN -> Icons.Straight
}
