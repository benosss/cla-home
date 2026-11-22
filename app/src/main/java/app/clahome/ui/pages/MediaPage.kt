package app.clahome.ui.pages

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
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
import app.clahome.ui.components.IconTile
import app.clahome.ui.components.ProgressBar
import app.clahome.ui.components.NextTurnChipSlot
import app.clahome.ui.components.VisualizerBars
import app.clahome.ui.components.visualizerEnergy
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.home.NOW_PLAYING_ART
import app.clahome.ui.home.PlayPauseButton
import app.clahome.ui.home.SkipDirection
import app.clahome.ui.home.TrackArtwork
import app.clahome.ui.home.TrackLineText
import app.clahome.ui.home.appColor
import app.clahome.ui.home.rememberPauseScale
import app.clahome.ui.home.rememberSkipDirection
import app.clahome.ui.home.skipAction
import app.clahome.ui.home.trackId
import app.clahome.ui.home.isBluetoothSource
import app.clahome.ui.home.songTint
import app.clahome.ui.motion.CARD_TINT_MS
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.iosVerticalScroll
import app.clahome.ui.motion.sharedArtwork
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text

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
private val NEXT_W = Tokens.CONTENT_RIGHT - NEXT_X

@Composable
internal fun MediaPage(m: MediaModel, actions: MediaActions) {
    val focus = LocalKnobFocus.current
    // Previous and next (taps and the knob's push on them) tell the track change which way to slide.
    val a = remember(actions) {
        MediaActions(
            openApp = actions.openApp,
            openRadio = actions.openRadio,
            openBtMusic = actions.openBtMusic,
            prev = skipAction(SkipDirection.PREV, actions.prev),
            playPause = actions.playPause,
            next = skipAction(SkipDirection.NEXT, actions.next),
            seekTo = actions.seekTo,
            shuffle = actions.shuffle,
            repeat = actions.repeat,
            like = actions.like,
            skipToQueueItem = actions.skipToQueueItem,
        )
    }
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
        // The list scrolls the iOS way (1:1 drag, iOS deceleration, rubber-band edges). Its viewport reaches
        // [LIST_BLEED] into the card's padding so the knob's focus ring is never clipped at the edges.
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(SOURCES_W.px, Tokens.USABLE_H.px), padding = 24 - LIST_BLEED) {
            Column(Modifier.fillMaxSize().iosVerticalScroll(rememberScrollState()).padding(LIST_BLEED.px)) {
                BasicText("Sources", style = sub(22), modifier = Modifier.padding(start = 8.px, top = 8.px))
                Spacer(Modifier.height(16.px))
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
            else -> "Open"
        }
        return Source(label, subtitle, icon, active, locked) { if (!active || !moving) a.openApp(pkg) }
    }
    return listOf(
        app("Spotify", Packages.SPOTIFY, Icons.Spotify),
        app("YT Music", Packages.YT_MUSIC, Icons.Youtube),
        Source("Car radio", "Audio 20 screen", Icons.Radio, active = false, locked = false, onClick = a.openRadio),
        Source("Bluetooth", if (bt) (if (media?.isPlaying == true) "Playing from phone" else "Paused") else "Phone audio", Icons.Bluetooth, active = bt, locked = false, onClick = a.openBtMusic),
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

@Composable
private fun SourceRow(s: Source, focused: Boolean) {
    val ink = LocalInk.current
    Row(
        Modifier
            .tap(enabled = !s.locked, onClick = s.onClick)
            .focusRing(focused, 20)
            .fillMaxWidth()
            .height(100.px)
            .padding(horizontal = 8.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(s.icon, size = 60, iconSize = 30, radius = 18, active = s.active, background = Tokens.Button, tint = ink.silver, enabled = !s.locked)
        Spacer(Modifier.width(20.px))
        Column(Modifier.weight(1f)) {
            BasicText(s.label, style = text(24, FontWeight.SemiBold, color = if (s.locked) Tokens.Sub else ink.primary))
            Spacer(Modifier.height(4.px))
            BasicText(s.subtitle, style = sub(20))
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
    val motion = LocalMotion.current
    val c1 = animateColorAsState(colors.c1, motion.colorSpec(CARD_TINT_MS), label = "np-c1")
    val c2 = animateColorAsState(colors.c2, motion.colorSpec(CARD_TINT_MS), label = "np-c2")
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
                // Rests smaller while paused (0.92, iOS Music) and grows back on play; the scale is read in the layer.
                val pauseScale = rememberPauseScale(media.isPlaying)
                Box(
                    Modifier
                        .size(300.px)
                        // The music card's artwork flies in here from Home, and back (parked).
                        .sharedArtwork(NOW_PLAYING_ART)
                        .graphicsLayer {
                            scaleX = pauseScale.value
                            scaleY = pauseScale.value
                        }
                        .clip(artShape)
                        .background(Color(0xFF1A1A1F)),
                    contentAlignment = Alignment.Center,
                ) {
                    // A track change dissolves to the new artwork (scale 0.98 to 1).
                    TrackArtwork(media.trackId, media.art, Modifier.fillMaxSize()) { art ->
                        if (art != null) {
                            Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = if (m.night) 0.7f else 1f)
                        } else {
                            Icon(Icons.Music, 80, ink.silver.copy(alpha = 0.35f))
                        }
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
                    // On a track change each line that changes slides 24 px in the skip direction and crossfades;
                    // a line that stays the same (the same artist, the same album) stands still.
                    val direction = rememberSkipDirection(media)
                    val track = media.trackId
                    TrackLineText(media.title, track, direction, Modifier.fillMaxWidth()) {
                        BasicText(it, style = text(52, FontWeight.Bold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(10.px))
                    TrackLineText(media.artist.orEmpty(), track, direction, Modifier.fillMaxWidth()) {
                        BasicText(it, style = sub(26), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(6.px))
                    TrackLineText(media.album.orEmpty(), track, direction, Modifier.fillMaxWidth()) {
                        BasicText(it, style = sub(20), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.weight(1f))
                    if (media.liked != null) {
                        // Liked = a filled heart in white; not liked = an outline in silver. The tile stays a plain
                        // button, so it never competes with the metal play button (A2).
                        val liked = media.liked == true
                        IconTile(
                            if (liked) Icons.HeartFilled else Icons.Heart, size = 80, iconSize = 36, radius = 24, background = Tokens.Button,
                            tint = if (liked) ink.primary else ink.silver, focused = focused(TransportControl.Kind.LIKE),
                            contentDescription = if (liked) "Liked" else "Like", onClick = a.like,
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
                    BasicText(Format.duration(pos * 1000), style = sub(22))
                    Spacer(Modifier.weight(1f))
                    BasicText(if (media.durationMs > 0) Format.duration(media.durationMs) else "Live", style = sub(22))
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
                IconTile(Icons.Shuffle, size = 80, iconSize = 30, radius = 40, tint = ink.silver, enabled = media.shuffle != null, active = media.shuffle == true, focused = focused(TransportControl.Kind.SHUFFLE), onClick = a.shuffle)
                IconTile(Icons.SkipBack, size = 88, iconSize = 42, radius = 44, tint = ink.silver, focused = focused(TransportControl.Kind.PREV), onClick = a.prev)
                PlayPauseButton(96, media.isPlaying, 40, focused = focused(TransportControl.Kind.PLAY_PAUSE), onClick = a.playPause)
                IconTile(Icons.SkipForward, size = 88, iconSize = 42, radius = 44, tint = ink.silver, focused = focused(TransportControl.Kind.NEXT), onClick = a.next)
                IconTile(Icons.Repeat, size = 80, iconSize = 30, radius = 40, tint = ink.silver, enabled = media.repeat != null, active = media.repeat == RepeatMode.ALL || media.repeat == RepeatMode.ONE, focused = focused(TransportControl.Kind.REPEAT), onClick = a.repeat)
            }
        }
    }
}

/** How far the scrolling lists' viewports reach into their cards' padding: room for the 8 px focus ring. */
private const val LIST_BLEED = 12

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
    // Scrolls the iOS way, like Sources; the viewport reaches into the padding so focus rings aren't clipped.
    ClaCard(modifier, padding = 28 - LIST_BLEED) {
        Column(Modifier.fillMaxSize().iosVerticalScroll(rememberScrollState()).padding(LIST_BLEED.px)) {
            // The chip and Up next move as one block when a turn starts or ends (no jump, no overlap).
            NextTurnChipSlot(m.nextTurn, chipModifier = Modifier.fillMaxWidth(), maxWidth = NEXT_W, gap = 28) {
                Column {
                    BasicText("Up next", style = sub(22))
                    Spacer(Modifier.height(12.px))
                    if (queue.isEmpty()) {
                        Spacer(Modifier.height(4.px))
                        BasicText(upNextEmptyText(m.media), style = sub(22))
                    }
                    queue.forEachIndexed { i, item ->
                        // A tap plays it in the app (skipToQueueItem); an entry without a queue id can't be played.
                        Row(
                            Modifier
                                .tap(enabled = item.playable) { a.skipToQueueItem(item) }
                                .focusRing(focus.isFocused(focusBase + i), 16)
                                .fillMaxWidth()
                                .height(88.px),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(64.px).clip(RoundedCornerShape(12.px)).background(Color(0xFF1A1A1F)), contentAlignment = Alignment.Center) {
                                val art = item.art
                                if (art != null) Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = if (m.night) 0.7f else 1f)
                                else Icon(Icons.Music, 28, ink.silver.copy(alpha = 0.35f))
                            }
                            Spacer(Modifier.width(18.px))
                            Column {
                                BasicText(item.title, style = text(22, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(4.px))
                                BasicText(item.artist.orEmpty(), style = sub(22), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}
