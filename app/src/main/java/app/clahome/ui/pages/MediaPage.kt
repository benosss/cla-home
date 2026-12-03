package app.clahome.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.MediaColors
import app.clahome.core.MediaState
import app.clahome.core.NextTurn
import app.clahome.core.Packages
import app.clahome.core.QueueItem
import app.clahome.core.RepeatMode
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.Format
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.Figures
import app.clahome.ui.components.IconTile
import app.clahome.ui.components.MetalCircle
import app.clahome.ui.components.OutlineIconButton
import app.clahome.ui.components.ProgressBar
import app.clahome.ui.components.NextTurnChip
import app.clahome.ui.components.VisualizerBars
import app.clahome.ui.components.visualizerEnergy
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.home.appColor
import app.clahome.ui.home.isBluetoothSource
import app.clahome.ui.home.songTint
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Radius
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.bigStyle
import app.clahome.ui.theme.bodyStyle
import app.clahome.ui.theme.px
import app.clahome.ui.theme.secondaryStyle
import app.clahome.ui.theme.titleStyle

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
    /** Plays an Up next entry (`MediaRepository.skipToQueueItem`). */
    val skipToQueueItem: (QueueItem) -> Unit = {},
)

private const val SOURCES_W = 360
private const val NOW_W = 840
private val NOW_X = Tokens.CONTENT_X + SOURCES_W + Tokens.GAP
private val NEXT_X = NOW_X + NOW_W + Tokens.GAP
private val NEXT_W = Tokens.SCREEN_W - Tokens.PAD - NEXT_X

@Composable
internal fun MediaPage(m: MediaModel, a: MediaActions) {
    val focus = LocalKnobFocus.current
    val sources = mediaSources(m.media, m.moving, a)
    // Knob order: the four sources, the transport row left to right (only the controls that exist), then Up next.
    val transport = transportControls(m.media, a)
    val queue = upNextRows(m.media)
    val queueBase = sources.size + transport.size
    BindKnobFocus(queueBase + queue.size) { i ->
        when {
            i < sources.size -> sources[i].takeIf { !it.locked }?.onClick?.invoke()
            i < queueBase -> transport[i - sources.size].action()
            else -> queue[i - queueBase].takeIf { it.playable }?.let(a.skipToQueueItem)
        }
    }

    Box(Modifier.fillMaxSize()) {
        // No "Sources" heading (DESIGN-v3): the list explains itself.
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(SOURCES_W.px, Tokens.USABLE_H.px), padding = 24) {
            Column(verticalArrangement = Arrangement.spacedBy(8.px)) {
                sources.forEachIndexed { i, s -> SourceRow(s, focus.isFocused(i)) }
            }
        }
        NowPlayingCard(m, a, transport, Modifier.offset(NOW_X.px, Tokens.PAD.px).size(NOW_W.px, Tokens.USABLE_H.px), focusBase = sources.size)
        UpNextCard(m, queue, a, Modifier.offset(NEXT_X.px, Tokens.PAD.px).size(NEXT_W.px, Tokens.USABLE_H.px), focusBase = queueBase)
    }
}

internal class Source(
    val label: String,
    val subtitle: String,
    val icon: ImageVector,
    val active: Boolean,
    /** Opens a full-screen app UI while moving: locked (A12). */
    val locked: Boolean,
    val onClick: () -> Unit,
)

/**
 * The Media page sources (D6, B1, B10). Spotify and YT Music open their own full-screen apps, so they lock
 * while moving unless they are already the playing source (then a tap does nothing new). Car radio opens the
 * car's own Audio 20 screen and Bluetooth the stock BT music screen: both are the car's driving UIs.
 * The subtitles say what the row is or does in the driver's words (DESIGN-v3 "Words"), never a system name.
 */
internal fun mediaSources(media: MediaState?, moving: Boolean, a: MediaActions): List<Source> {
    val bt = isBluetoothSource(media?.appPackage)
    fun app(label: String, pkg: String, icon: ImageVector): Source {
        val active = media?.appPackage == pkg
        val locked = moving && !active
        val subtitle = when {
            locked -> "When parked"
            active && media?.isPlaying == true -> "Playing"
            active -> "Paused"
            else -> "Not playing"
        }
        return Source(label, subtitle, icon, active, locked) { if (!active || !moving) a.openApp(pkg) }
    }
    return listOf(
        app("Spotify", Packages.SPOTIFY, Icons.Spotify),
        app("YT Music", Packages.YT_MUSIC, Icons.Youtube),
        Source("Car radio", "Opens the car's radio", Icons.Radio, active = false, locked = false, onClick = a.openRadio),
        Source(
            "Bluetooth",
            when {
                !bt -> "Audio from your phone"
                media?.isPlaying == true -> "Playing"
                else -> "Paused"
            },
            Icons.Bluetooth,
            active = bt,
            locked = false,
            onClick = a.openBtMusic,
        ),
    )
}

/** Height of the seek strip: the 16 px bar sits in an 80 px touch target (A8). */
internal const val SEEK_TARGET_PX = 80

/** The position a tap or drag at [x] on a strip [width] wide seeks to, clamped to the track. */
internal fun seekPosition(x: Float, width: Float, durationMs: Long): Long =
    if (width <= 0f) 0L else ((x / width).coerceIn(0f, 1f) * durationMs).toLong()

/** One control of the transport row, for knob focus. */
internal class TransportControl(val kind: Kind, val action: () -> Unit) {
    enum class Kind { SHUFFLE, PREV, PLAY_PAUSE, NEXT, REPEAT, LIKE }
}

/** The transport controls the active app supports, left to right, then the heart (when the app exposes likes). */
internal fun transportControls(media: MediaState?, a: MediaActions): List<TransportControl> {
    if (media == null) return emptyList()
    return buildList {
        if (media.shuffle != null) add(TransportControl(TransportControl.Kind.SHUFFLE, a.shuffle))
        add(TransportControl(TransportControl.Kind.PREV, a.prev))
        add(TransportControl(TransportControl.Kind.PLAY_PAUSE, a.playPause))
        add(TransportControl(TransportControl.Kind.NEXT, a.next))
        if (media.repeat != null) add(TransportControl(TransportControl.Kind.REPEAT, a.repeat))
        if (media.liked != null) add(TransportControl(TransportControl.Kind.LIKE, a.like))
    }
}

/**
 * One source: a bare icon and two lines. The playing source's row is selected (the brighter control surface), never
 * metal: metal is for the play button and the active rail item only (DESIGN-v3).
 */
@Composable
private fun SourceRow(s: Source, focused: Boolean) {
    val ink = LocalInk.current
    Row(
        Modifier
            .focusRing(focused, Radius.CONTROL)
            .fillMaxWidth()
            .height(100.px)
            .then(if (s.active) Modifier.background(Tokens.Selected, RoundedCornerShape(Radius.CONTROL.px)) else Modifier)
            .tap(enabled = !s.locked, onClick = s.onClick)
            .padding(horizontal = 14.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(s.icon, 34, if (s.locked) ink.silver.copy(alpha = 0.4f) else if (s.active) ink.primary else ink.silver)
        Spacer(Modifier.width(16.px))
        Column(Modifier.weight(1f)) {
            BasicText(s.label, style = bodyStyle(bold = true, color = if (s.locked) Tokens.Sub else ink.primary), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.px))
            BasicText(s.subtitle, style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (s.locked) Icon(Icons.Lock, 26, ink.silver.copy(alpha = 0.6f))
    }
}

@Composable
private fun NowPlayingCard(m: MediaModel, a: MediaActions, transport: List<TransportControl>, modifier: Modifier, focusBase: Int) {
    val ink = LocalInk.current
    val focus = LocalKnobFocus.current
    fun focused(kind: TransportControl.Kind): Boolean {
        val i = transport.indexOfFirst { it.kind == kind }
        return i >= 0 && focus.isFocused(focusBase + i)
    }
    val media = m.media
    val colors = media?.colors ?: MediaColors.Neutral
    val c1 = animateColorAsState(colors.c1, tween(1_500), label = "np-c1")
    val c2 = animateColorAsState(colors.c2, tween(1_500), label = "np-c2")
    val shape = RoundedCornerShape(Radius.PANEL.px)
    Box(modifier.songTint(c1, c2, Radius.PANEL.toFloat()).border(1.px, Color(0x1AFFFFFF), shape).padding(32.px)) {
        if (media == null) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(Icons.Music, 72, ink.silver.copy(alpha = 0.5f))
                Spacer(Modifier.height(24.px))
                BasicText("Nothing playing", style = titleStyle())
                Spacer(Modifier.height(12.px))
                BasicText("Choose a source on the left", style = secondaryStyle())
            }
            return@Box
        }
        Column(Modifier.fillMaxSize()) {
            Row {
                val artShape = RoundedCornerShape(Radius.CONTROL.px)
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
                        Box(Modifier.size(10.px).background(appColor(media.appPackage), CircleShape))
                        Spacer(Modifier.width(10.px))
                        val handoff by remember(media) { derivedStateOf { media.showsHandoffNotice(m.nowMs.value) } }
                        BasicText(if (handoff) "Continued from iPhone" else media.appLabel, style = secondaryStyle(), maxLines = 1)
                    }
                    Spacer(Modifier.height(16.px))
                    // A title that needs two lines takes the album's room, so the heart keeps its space (fit at 1920x720).
                    var titleLines by remember(media.title) { mutableIntStateOf(1) }
                    BasicText(
                        media.title,
                        style = bigStyle(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { titleLines = it.lineCount },
                    )
                    Spacer(Modifier.height(10.px))
                    BasicText(media.artist.orEmpty(), style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (titleLines < 2) {
                        Spacer(Modifier.height(4.px))
                        BasicText(media.album.orEmpty(), style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.weight(1f))
                    if (media.liked != null) {
                        // An outline icon button (DESIGN-v3): liked = a filled white heart, not liked = a silver outline.
                        // No fill and no metal, so it never competes with the play button (A2).
                        val liked = media.liked == true
                        OutlineIconButton(
                            if (liked) Icons.HeartFilled else Icons.Heart, size = 80, iconSize = 36,
                            tint = if (liked) ink.primary else ink.silver,
                            contentDescription = if (liked) "Liked" else "Like",
                            focused = focused(TransportControl.Kind.LIKE),
                            onClick = a.like,
                        )
                    }
                }
            }
            Spacer(Modifier.height(28.px))
            val energy = remember { derivedStateOf { visualizerEnergy(m.speedKmh.value) } }
            VisualizerBars(m.levels, bars = 64, barWidth = 8, maxHeight = 84, energy = energy, c1 = c1, c2 = c2)
            // The seek strip below is 80 tall with the 16 px bar centred: its own padding replaces the old 24 px gap.
            val now = m.nowMs
            val fraction = { if (media.durationMs > 0) media.positionAt(now.value).toFloat() / media.durationMs else 0f }
            // Seeking only when parked, by tap or drag anywhere on an 80 px tall strip (A8 target size).
            val canSeek = !m.moving && media.durationMs > 0
            val seek = if (canSeek) {
                Modifier
                    .pointerInput(media.durationMs) {
                        detectTapGestures { o -> a.seekTo(seekPosition(o.x, size.width.toFloat(), media.durationMs)) }
                    }
                    .pointerInput(media.durationMs) {
                        // One seek where the finger lifts, not a seek per move event.
                        var x = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { x = it.x },
                            onDragEnd = { a.seekTo(seekPosition(x, size.width.toFloat(), media.durationMs)) },
                            onHorizontalDrag = { change, _ -> x = change.position.x },
                        )
                    }
            } else Modifier
            // A position thumb only for a known length and only when seeking works (not while moving, live streams or
            // the phone's Bluetooth audio), so it never invites a tap that is ignored.
            Box(Modifier.fillMaxWidth().height(SEEK_TARGET_PX.px).then(seek), contentAlignment = Alignment.Center) {
                ProgressBar(fraction, ink.silver, thumb = if (canSeek) 16 else 0, modifier = Modifier.height(16.px))
            }

            // The phone's Bluetooth audio reports no position or length: no times at all rather than a made-up clock.
            if (media.appPackage != Packages.BT_AUDIO) {
                Row(Modifier.fillMaxWidth()) {
                    val pos by remember(media) { derivedStateOf { media.positionAt(now.value) / 1000 } }
                    Figures(Format.duration(pos * 1000), secondaryStyle())
                    Spacer(Modifier.weight(1f))
                    Figures(if (media.durationMs > 0) Format.duration(media.durationMs) else "Live", secondaryStyle())
                }
            } else {
                Spacer(Modifier.height(30.px))
            }
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(64.px, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Shuffle and repeat on: the selected surface, not metal (DESIGN-v3: metal only on play).
                IconTile(Icons.Shuffle, size = 80, iconSize = 30, round = true, tint = ink.silver, enabled = media.shuffle != null, selected = media.shuffle == true, focused = focused(TransportControl.Kind.SHUFFLE), contentDescription = "Shuffle", onClick = a.shuffle)
                IconTile(Icons.SkipBack, size = 88, iconSize = 42, round = true, tint = ink.silver, focused = focused(TransportControl.Kind.PREV), contentDescription = "Previous", onClick = a.prev)
                MetalCircle(96, if (media.isPlaying) Icons.Pause else Icons.Play, 40, focused = focused(TransportControl.Kind.PLAY_PAUSE), onClick = a.playPause)
                IconTile(Icons.SkipForward, size = 88, iconSize = 42, round = true, tint = ink.silver, focused = focused(TransportControl.Kind.NEXT), contentDescription = "Next", onClick = a.next)
                IconTile(Icons.Repeat, size = 80, iconSize = 30, round = true, tint = ink.silver, enabled = media.repeat != null, selected = media.repeat == RepeatMode.ALL || media.repeat == RepeatMode.ONE, focused = focused(TransportControl.Kind.REPEAT), contentDescription = "Repeat", onClick = a.repeat)
            }
        }
    }
}

/** Up next rows on the Media page: at most [UP_NEXT_ROWS] (A12 caps lists at 6 while moving). */
internal const val UP_NEXT_ROWS = 4

internal fun upNextRows(media: MediaState?): List<QueueItem> = media?.queue.orEmpty().take(UP_NEXT_ROWS)

/** What Up next says when it has no rows. */
internal fun upNextEmptyText(media: MediaState?): String = when {
    media == null -> "Nothing queued"
    isBluetoothSource(media.appPackage) -> "The phone doesn't share its queue"
    media.queueShared -> "Nothing after this song"
    else -> "The app doesn't share its queue"
}

@Composable
private fun UpNextCard(m: MediaModel, queue: List<QueueItem>, a: MediaActions, modifier: Modifier, focusBase: Int) {
    val ink = LocalInk.current
    val focus = LocalKnobFocus.current
    ClaCard(modifier, padding = 28) {
        Column(Modifier.fillMaxSize()) {
            m.nextTurn?.let { turn ->
                NextTurnChip(turn, Modifier.fillMaxWidth(), maxWidth = NEXT_W)
                Spacer(Modifier.height(28.px))
            }
            BasicText("Up next", style = secondaryStyle())
            Spacer(Modifier.height(12.px))
            if (queue.isEmpty()) {
                BasicText(upNextEmptyText(m.media), style = bodyStyle(color = ink.silver), maxLines = 2)
            }
            // Thumbnails only when the app shares artwork: a column of empty placeholder squares says nothing.
            val showArt = queue.any { it.art != null }
            queue.forEachIndexed { i, item ->
                // A tap plays it in the app (skipToQueueItem); an entry without a queue id can't be played.
                Row(
                    Modifier
                        .focusRing(focus.isFocused(focusBase + i), Radius.CONTROL)
                        .fillMaxWidth()
                        .height(88.px)
                        .tap(enabled = item.playable) { a.skipToQueueItem(item) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showArt) {
                        Box(Modifier.size(64.px).clip(RoundedCornerShape(Radius.CONTROL.px)).background(Color(0xFF1A1A1F)), contentAlignment = Alignment.Center) {
                            val art = item.art
                            if (art != null) Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = if (m.night) 0.7f else 1f)
                            else Icon(Icons.Music, 28, ink.silver.copy(alpha = 0.35f))
                        }
                        Spacer(Modifier.width(18.px))
                    }
                    Column {
                        BasicText(item.title, style = bodyStyle(bold = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.px))
                        BasicText(item.artist.orEmpty(), style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
