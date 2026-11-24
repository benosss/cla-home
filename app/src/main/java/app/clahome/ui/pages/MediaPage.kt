package app.clahome.ui.pages

import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.clahome.core.MediaColors
import app.clahome.core.MediaState
import app.clahome.core.NextTurn
import app.clahome.core.Packages
import app.clahome.core.RepeatMode
import app.clahome.media.picks.CollectionMapping
import app.clahome.media.picks.CollectionState
import app.clahome.media.picks.MusicPicks
import app.clahome.media.picks.Pick
import app.clahome.media.picks.PickList
import app.clahome.media.picks.PickTab
import app.clahome.media.picks.PicksMapping
import app.clahome.media.picks.PlayingContext
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.Format
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.IconTile
import app.clahome.ui.components.NextTurnChipSlot
import app.clahome.ui.components.ProgressBar
import app.clahome.ui.components.ProgressVisualizer
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.components.visualizerEnergy
import app.clahome.ui.home.HANDOFF_NOTICE
import app.clahome.ui.home.NOW_PLAYING_ART
import app.clahome.ui.home.OPEN_PREFIX
import app.clahome.ui.home.PLAY_PREFIX
import app.clahome.ui.home.PickChips
import app.clahome.ui.home.PlayPauseButton
import app.clahome.ui.home.SignInPrompt
import app.clahome.ui.home.SkipDirection
import app.clahome.ui.home.TrackArtwork
import app.clahome.ui.home.TrackLineText
import app.clahome.ui.home.chipLabel
import app.clahome.ui.home.emptyText
import app.clahome.ui.home.isBluetoothSource
import app.clahome.ui.home.placeholderBrush
import app.clahome.ui.home.queueHasItems
import app.clahome.ui.home.rememberCover
import app.clahome.ui.home.rememberPauseScale
import app.clahome.ui.home.rememberSkipDirection
import app.clahome.ui.home.shownTab
import app.clahome.ui.home.skipAction
import app.clahome.ui.home.songTint
import app.clahome.ui.home.tabsFor
import app.clahome.ui.home.trackId
import app.clahome.ui.motion.CARD_TINT_MS
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.Thresholds
import app.clahome.ui.motion.animateToLeading
import app.clahome.ui.motion.iosVerticalScroll
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.motion.sharedArtwork
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * The Media page, v4 (owner-approved mock-ups docs/mocks/media-v4/: a.html playlist open, b.html now playing).
 *
 * Left to right: the slim source bar (icons only), then either
 * - Now playing: the wide player card (art, title, the "From <playlist>" chip, the progress visualiser, the progress
 *   bar and times, the transport) and the side card (the Home music card's chips: Up next, Recent, Playlists, as rows);
 * - a playlist or album open (MediaPlaylist.kt): its header and songs in two columns, and the compact player.
 * The rail at the right is the app's. Sizes are the mock-ups' px.
 */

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

/** A playlist or album to open on the Media page, with what is known before it loads (from the cover tapped). */
@Immutable
internal data class OpenCollection(
    val uri: String,
    val title: String? = null,
    val artUrl: String? = null,
    /** The cover bitmap that was tapped (Home's, smaller): the header shows it until its own size has loaded. */
    val seed: ImageBitmap? = null,
)

/**
 * The Media page's state that outlives the page (UiModule's UiState holds one): a playlist a Home cover asked to open,
 * the side card's chip, the "back to Now playing" requests of the rail's Music tab, and the page's decoded covers.
 * Main thread.
 */
@Stable
internal class MediaMemory {
    private var pending: OpenCollection? = null

    /** The next Media page opens [c] (a Playlists cover on Home); the caller then navigates to the page. */
    fun openOnArrival(c: OpenCollection) {
        pending = c
    }

    /** What a new Media page opens with (once): a Home cover's playlist, else null (Now playing). */
    fun takePending(): OpenCollection? = pending.also { pending = null }

    /** Bumped by the rail's Music tab while the Media page shows: back to Now playing. */
    var nowPlayingRequests by mutableIntStateOf(0)
        private set

    fun showNowPlaying() {
        pending = null
        nowPlayingRequests++
    }

    /** The side card's chip the owner picked this session (null = the card picks, like Home's). */
    var picked: PickTab? by mutableStateOf(null)

    /** Decoded covers by "url@size": the playlist rows (56 px) and headers. About 16 KB per row cover. */
    val covers = LruCache<String, ImageBitmap>(COVER_MEMORY)
}

private const val COVER_MEMORY = 96

// ---- Geometry (px, the mock-ups) ----

internal const val SOURCE_W = 112
internal val MAIN_X = Tokens.CONTENT_X + SOURCE_W + Tokens.GAP // 160
internal const val PLAYER_W = 864
internal val SIDE_X = MAIN_X + PLAYER_W + Tokens.GAP // 1048
internal val SIDE_W = Tokens.CONTENT_RIGHT - SIDE_X // 712
internal const val PLAYLIST_W = 1104
internal val MINI_X = MAIN_X + PLAYLIST_W + Tokens.GAP // 1288
internal val MINI_W = Tokens.CONTENT_RIGHT - MINI_X // 472

/**
 * The Media page. [picks] supplies the side card's lists and the playlists (null: no picks wired, Up next only).
 *
 * Knob (REQUIREMENTS F4, consistent with the other pages): at tab level a turn or slide switches the rail tab; a push
 * enters the page (owner 2026-11-24, like Phone, Car, Apps and Settings): the ring shows on the side card's first row,
 * a turn walks the rows and a push plays or opens one, knob Back returns to tab level. With a playlist open the page holds the knob: a turn walks the songs by number (the
 * ring appears on the playing song, else the first), a push plays the focused song (with no ring yet it only shows
 * it), Back returns to Now playing with the ring on that playlist's row of the side card (turn walks the rows, push
 * opens or plays one), and Back again leaves the page level.
 */
@Composable
internal fun MediaPage(m: MediaModel, actions: MediaActions, picks: MusicPicks?, memory: MediaMemory) {
    // Previous and next (taps) tell the track change which way to slide.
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
        )
    }
    var open by remember { mutableStateOf(memory.takePending()) }
    // Opened by the knob (a push on a side-card row): its ring goes straight onto the playing song. A touch shows no
    // ring (F4); the first turn or push brings it there.
    var openedByKnob by remember { mutableStateOf(false) }
    // The knob came back from a playlist: its ring goes to that playlist's row of the side card.
    var knobReturn by remember { mutableStateOf<KnobReturn?>(null) }
    val firstRequests = remember { memory.nowPlayingRequests }
    LaunchedEffect(memory.nowPlayingRequests) { if (memory.nowPlayingRequests != firstRequests) open = null }
    LaunchedEffect(picks, m.media?.trackId) { picks?.refreshPlaying() }

    val openPlaylist: (OpenCollection) -> Unit = { c ->
        knobReturn = null
        openedByKnob = false
        open = c
    }
    val focus = LocalKnobFocus.current
    val sources = mediaSources(m.media, m.moving, a)

    // The side card's list (Now playing) and the open playlist's songs, here so the knob binds to the view on show.
    val tabs = tabsFor(playing = m.media != null)
    val upNext = rememberList(picks, PickTab.UP_NEXT, m.media)
    val shownTab = shownTab(memory.picked, playing = m.media != null, queueHasItems = queueHasItems(upNext.value, m.media)).takeIf { it in tabs } ?: tabs.first()
    val sideList = rememberList(picks, shownTab, m.media)
    val collectionState = rememberCollection(picks, open?.uri)
    val playing by (picks?.playing ?: NO_CONTEXT).collectAsStateWithLifecycle()

    val current = open
    if (current != null) {
        val songs = (collectionState.value as? CollectionState.Ready)?.collection?.songs.orEmpty()
        val target = CollectionMapping.targetIndex(songs, playing?.trackUri?.takeIf { playing?.contextUri == current.uri }, m.media?.title, m.media?.artist)
        BindKnobFocus(
            count = songs.size,
            entry = target.coerceAtLeast(0),
            enterFor = if (songs.isNotEmpty() && openedByKnob) current else null,
            holdsKnob = true,
            onBack = {
                knobReturn = KnobReturn(current.uri)
                memory.picked = PickTab.PLAYLISTS
                open = null
                true
            },
        ) { i -> songs.getOrNull(i)?.let { picks?.playInContext(current.uri, it.uri) } }
    } else {
        val items = (sideList.value as? PickList.Ready)?.items.orEmpty()
        val ret = knobReturn
        BindKnobFocus(
            count = items.size,
            entry = ret?.let { r -> items.indexOfFirst { it.key == r.uri } }?.coerceAtLeast(0) ?: 0,
            enterFor = if (ret != null && items.isNotEmpty()) ret else null,
        ) { i ->
            items.getOrNull(i)?.let {
                pickAction(it, picks, openPlaylist)
                if (it.kind == Pick.Kind.PLAYLIST) openedByKnob = true
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        SourceBar(
            sources,
            onLibrary = {
                memory.picked = PickTab.PLAYLISTS
                open = null
            },
            Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(SOURCE_W.px, Tokens.USABLE_H.px),
        )
        val motion = LocalMotion.current
        AnimatedContent(
            targetState = open,
            contentKey = { it?.uri },
            // Opening fades the playlist in (its header and rows rise on their own); back to Now playing on the exit token.
            transitionSpec = {
                if (targetState != null) ContentTransform(motion.fadeIn(Springs.Smooth), motion.fadeOut(Springs.Exit), sizeTransform = null)
                else ContentTransform(motion.fadeIn(Springs.Smooth), motion.fadeOut(Springs.Exit), sizeTransform = null)
            },
            label = "media-view",
            modifier = Modifier.fillMaxSize(),
        ) { view ->
            if (view == null) {
                NowPlayingView(m, a, picks, memory, tabs, shownTab, sideList.value, playing, openPlaylist)
            } else {
                PlaylistView(m, a, picks, memory, view, collectionState.value, playing, onBack = { open = null })
            }
        }
    }
}

/** Where the knob's ring goes when Back closed a playlist: its row in the side card's Playlists. */
private class KnobReturn(val uri: String)

private val NO_CONTEXT: StateFlow<PlayingContext?> = MutableStateFlow(null)
private val NO_COLLECTION: StateFlow<CollectionState> = MutableStateFlow(CollectionState.Loading)

/** A side-card list: the picks' own, or with no picks wired the session queue as Up next (and nothing else). */
@Composable
private fun rememberList(picks: MusicPicks?, tab: PickTab, media: MediaState?): State<PickList> {
    if (picks != null) return remember(picks, tab) { picks.list(tab) }.collectAsStateWithLifecycle()
    val queue = media?.queue.orEmpty()
    return remember(tab, queue) {
        val items = if (tab == PickTab.UP_NEXT) PicksMapping.upNext(queue) else emptyList()
        mutableStateOf(if (items.isEmpty()) PickList.Empty else PickList.Ready(items))
    }
}

@Composable
private fun rememberCollection(picks: MusicPicks?, uri: String?): State<CollectionState> =
    remember(picks, uri) { if (picks == null || uri == null) NO_COLLECTION else picks.collection(uri) }.collectAsStateWithLifecycle()

/** A side-card row: a playlist opens here; an Up next song skips to it; a Recent song plays at once. */
private fun pickAction(pick: Pick, picks: MusicPicks?, openPlaylist: (OpenCollection) -> Unit) {
    when (pick.kind) {
        Pick.Kind.PLAYLIST -> openPlaylist(OpenCollection(pick.key, pick.title, pick.artUrl))
        else -> picks?.play(pick)
    }
}

// ---- Sources ----

internal class Source(
    val label: String,
    val subtitle: String,
    val icon: ImageVector,
    val active: Boolean,
    /** Opens a full-screen app UI while moving: locked (A12). */
    val locked: Boolean,
    /** The tile's colour when active (the brand's). */
    val color: Color = Color.White,
    /** Playing now: the small dot on the tile. */
    val playing: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * The Media page sources (D6, B1, B10). Spotify and YT Music open their own full-screen apps, so they lock while moving
 * unless they are already the playing source (then a tap does nothing new). Car radio opens the car's own Audio 20
 * screen and Bluetooth the stock BT music screen: both are the car's driving UIs.
 */
internal fun mediaSources(media: MediaState?, moving: Boolean, a: MediaActions): List<Source> {
    val bt = isBluetoothSource(media?.appPackage)
    val isPlaying = media?.isPlaying == true
    fun app(label: String, pkg: String, icon: ImageVector, color: Color): Source {
        val active = media?.appPackage == pkg
        val locked = moving && !active
        val subtitle = when {
            locked -> "When parked"
            active && isPlaying -> "Playing"
            active -> "Paused"
            else -> "Open"
        }
        return Source(label, subtitle, icon, active, locked, color, playing = active && isPlaying) { if (!active || !moving) a.openApp(pkg) }
    }
    return listOf(
        app("Spotify", Packages.SPOTIFY, Icons.Spotify, Tokens.SpotifyGreen),
        app("YT Music", Packages.YT_MUSIC, Icons.Youtube, Tokens.YtMusicRed),
        Source("Car radio", "Audio 20 screen", Icons.Radio, active = false, locked = false, onClick = a.openRadio),
        Source(
            "Bluetooth",
            if (bt) (if (isPlaying) "Playing from phone" else "Paused") else "Phone audio",
            Icons.Bluetooth,
            active = bt,
            locked = false,
            color = BLUETOOTH_BLUE,
            playing = bt && isPlaying,
            onClick = a.openBtMusic,
        ),
    )
}

private val BLUETOOTH_BLUE = Color(0xFF5B9BFF)

/** The source tiles: 80 px, 20 apart, from 32 px down the 112 px card. */
private const val TILE = 80
private const val TILE_STEP = 100
private const val TILE_TOP = 32
private const val TILE_INSET = (SOURCE_W - TILE) / 2

/** The active tile's surface: white 13 %. */
private val TILE_ON = Color(0x21FFFFFF)
private val TILE_ICON = Color(0xFFB9B9C0)

/**
 * The slim source bar: Spotify, YT Music, car radio, Bluetooth, a divider, then Library (the side card's Playlists).
 * The active source sits on a lighter tile in its brand colour, with a dot while it plays; the highlight glides to a
 * new source on the snappy token. Each tile says what it is and does for accessibility (no text on screen).
 */
@Composable
private fun SourceBar(sources: List<Source>, onLibrary: () -> Unit, modifier: Modifier) {
    val motion = LocalMotion.current
    val active = sources.indexOfFirst { it.active }
    val y = rememberMotionAnimatable(TILE_TOP + (active.coerceAtLeast(0) * TILE_STEP).toFloat(), Thresholds.OFFSET_PX)
    val shown = rememberMotionAnimatable(if (active >= 0) 1f else 0f)
    LaunchedEffect(active, motion) {
        if (active < 0) {
            shown.animateToLeading(0f, motion.fade(Springs.Snappy))
            return@LaunchedEffect
        }
        val target = (TILE_TOP + active * TILE_STEP).toFloat()
        if (shown.value == 0f) y.snapTo(target) else y.animateToLeading(target, motion.offset(Springs.Snappy))
        shown.animateToLeading(1f, motion.fade(Springs.Snappy))
    }
    ClaCard(modifier, padding = 0) {
        Box(
            Modifier.fillMaxSize().drawBehind {
                val a = shown.value
                if (a <= 0f) return@drawBehind
                drawRoundRect(TILE_ON, Offset(TILE_INSET.toFloat(), y.value), Size(TILE.toFloat(), TILE.toFloat()), CornerRadius(22f), alpha = a)
            },
        ) {
            sources.forEachIndexed { i, s -> SourceTile(s, Modifier.offset(TILE_INSET.px, (TILE_TOP + i * TILE_STEP).px)) }
            val dividerY = TILE_TOP + sources.size * TILE_STEP + 4
            Box(Modifier.offset(32.px, dividerY.px).size(48.px, 1.px).background(Color(0x1FFFFFFF)))
            LibraryTile(onLibrary, Modifier.offset(TILE_INSET.px, (dividerY + 25).px))
        }
    }
}

@Composable
private fun SourceTile(s: Source, modifier: Modifier) {
    val label = if (s.locked) "${s.label}, when parked" else s.label
    Box(
        modifier
            .semantics { contentDescription = label }
            .tap(enabled = !s.locked, onClick = s.onClick)
            .size(TILE.px),
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (s.active) s.color else TILE_ICON
        Icon(s.icon, 40, tint.copy(alpha = if (s.locked) 0.35f else 1f))
        if (s.playing) Box(Modifier.align(Alignment.TopEnd).offset((-10).px, 10.px).size(10.px).background(s.color, CircleShape))
        if (s.locked) Icon(Icons.Lock, 18, TILE_ICON.copy(alpha = 0.7f), Modifier.align(Alignment.BottomEnd).offset((-8).px, (-8).px))
    }
}

/** The side card's Playlists: the owner's library. */
internal const val LIBRARY_LABEL = "Library"

@Composable
private fun LibraryTile(onClick: () -> Unit, modifier: Modifier) {
    Box(
        modifier.semantics { contentDescription = LIBRARY_LABEL }.tap(onClick = onClick).size(TILE.px),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Library, 40, TILE_ICON)
    }
}

// ---- Now playing ----

/** Height of the seek strip: the 6 px bar sits in an 80 px touch target (A8). */
internal const val SEEK_TARGET_PX = 80

/** The position a tap or drag at [x] on a strip [width] wide seeks to, clamped to the track. */
internal fun seekPosition(x: Float, width: Float, durationMs: Long): Long =
    if (width <= 0f) 0L else ((x / width).coerceIn(0f, 1f) * durationMs).toLong()

/** Up next rows on the old Media page; the side card shows the whole picks list now (kept for the Home rules). */
internal const val UP_NEXT_ROWS = 4

internal fun upNextRows(media: MediaState?) = media?.queue.orEmpty().take(UP_NEXT_ROWS)

/** What Up next says when it has no rows. */
internal fun upNextEmptyText(media: MediaState?): String = when {
    media == null -> "Nothing queued"
    isBluetoothSource(media.appPackage) -> "The phone doesn't share its queue"
    media.queueShared -> "Nothing after this song"
    else -> "The app doesn't share its queue"
}

@Composable
private fun NowPlayingView(
    m: MediaModel,
    a: MediaActions,
    picks: MusicPicks?,
    memory: MediaMemory,
    tabs: List<PickTab>,
    shown: PickTab,
    list: PickList,
    playing: PlayingContext?,
    openPlaylist: (OpenCollection) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        PlayerCard(m, a, picks, memory, playing, openPlaylist, Modifier.offset(MAIN_X.px, Tokens.PAD.px).size(PLAYER_W.px, Tokens.USABLE_H.px))
        SideCard(m, picks, memory, tabs, shown, list, openPlaylist, Modifier.offset(SIDE_X.px, Tokens.PAD.px).size(SIDE_W.px, Tokens.USABLE_H.px))
    }
}

/** The song's colour for the visualiser: the glow colour (the art's, kept bright), dimmed a little at night. */
@Composable
internal fun rememberArtColor(media: MediaState?): State<Color> {
    val motion = LocalMotion.current
    return animateColorAsState((media?.colors ?: MediaColors.Neutral).glow1, motion.colorSpec(CARD_TINT_MS), label = "art-colour")
}

/** The playing context, when it is what the car shows (same song) and a playlist or album: the "From …" chip's. */
internal fun fromContext(media: MediaState?, playing: PlayingContext?): String? {
    if (media == null || media.appPackage != Packages.SPOTIFY || playing?.contextUri == null) return null
    if (playing.trackTitle != null && !playing.trackTitle.equals(media.title, ignoreCase = true)) return null
    return playing.contextUri
}

@Composable
private fun PlayerCard(
    m: MediaModel,
    a: MediaActions,
    picks: MusicPicks?,
    memory: MediaMemory,
    playing: PlayingContext?,
    openPlaylist: (OpenCollection) -> Unit,
    modifier: Modifier,
) {
    val ink = LocalInk.current
    val media = m.media
    val colors = media?.colors ?: MediaColors.Neutral
    val motion = LocalMotion.current
    val c1 = animateColorAsState(colors.c1, motion.colorSpec(CARD_TINT_MS), label = "np-c1")
    val c2 = animateColorAsState(colors.c2, motion.colorSpec(CARD_TINT_MS), label = "np-c2")
    val shape = RoundedCornerShape(28.px)
    Box(modifier.songTint(c1, c2, 28f).border(1.px, Color(0x1AFFFFFF), shape)) {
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
        val artShape = RoundedCornerShape(24.px)
        // Rests smaller while paused (0.92, iOS Music) and grows back on play; the scale is read in the layer.
        val pauseScale = rememberPauseScale(media.isPlaying)
        Box(
            Modifier
                .offset(40.px, 40.px)
                .size(BIG_ART.px)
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
        // Title, artist, album and the "From" chip, centred beside the art. No source label: the source bar says it.
        Column(
            Modifier.offset(352.px, 40.px).size((PLAYER_W - 352 - 40).px, BIG_ART.px),
            verticalArrangement = Arrangement.Center,
        ) {
            // On a track change each line that changes slides 24 px in the skip direction and crossfades.
            val direction = rememberSkipDirection(media)
            val track = media.trackId
            TrackLineText(media.title, track, direction, Modifier.fillMaxWidth()) {
                BasicText(it, style = text(60, FontWeight.Bold, letterSpacing = -1f).copy(lineHeight = text(68).fontSize), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(6.px))
            TrackLineText(media.artist.orEmpty(), track, direction, Modifier.fillMaxWidth()) {
                BasicText(it, style = text(30, color = ARTIST_GREY), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(8.px))
            // "Continued from iPhone" takes the album's line for a few seconds after a handoff (A7).
            val handoff by remember(media) { derivedStateOf { media.showsHandoffNotice(m.nowMs.value) } }
            TrackLineText(if (handoff) HANDOFF_NOTICE else media.album.orEmpty(), track, direction, Modifier.fillMaxWidth()) {
                BasicText(it, style = sub(22), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val from = fromContext(media, playing)
            if (from != null && picks != null) FromChip(from, picks, memory, openPlaylist)
        }

        val energy = remember { derivedStateOf { visualizerEnergy(m.speedKmh.value) } }
        val now = m.nowMs
        val fraction = { if (media.durationMs > 0) media.positionAt(now.value).toFloat() / media.durationMs else 0f }
        val artColor = rememberArtColor(media)
        ProgressVisualizer(
            m.levels, bars = 56, barWidth = 8, maxHeight = 52, energy = energy, color = artColor, played = fraction,
            modifier = Modifier.offset(40.px, 352.px).width((PLAYER_W - 80).px),
            dim = if (m.night) NIGHT_BARS else 1f,
        )
        SeekBar(m, media, a, fraction, Modifier.offset(40.px, (435 - SEEK_TARGET_PX / 2).px).width((PLAYER_W - 80).px))
        // The phone's Bluetooth audio reports no position or length: no times at all rather than a made-up clock.
        if (media.appPackage != Packages.BT_AUDIO) Times(media, now, 22, Modifier.offset(40.px, 452.px).width((PLAYER_W - 80).px))
        Transport(media, a, tile = 80, play = 112, modifier = Modifier.offset(112.px, 520.px).size((PLAYER_W - 224).px, 112.px))
    }
}

private const val BIG_ART = 280
private val ARTIST_GREY = Color(0xFFB9B9C0)
private const val NIGHT_BARS = 0.8f

/** Seeking only when parked, by tap or drag anywhere on an 80 px tall strip (A8 target size); a 6 px bar. */
@Composable
internal fun SeekBar(m: MediaModel, media: MediaState, a: MediaActions, fraction: () -> Float, modifier: Modifier) {
    val ink = LocalInk.current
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
    Box(modifier.height(SEEK_TARGET_PX.px).then(seek), contentAlignment = Alignment.Center) {
        ProgressBar(fraction, ink.silver, track = 6, trackColor = Color(0x24FFFFFF))
    }
}

@Composable
internal fun Times(media: MediaState, now: State<Long>, size: Int, modifier: Modifier) {
    Row(modifier) {
        val pos by remember(media) { derivedStateOf { media.positionAt(now.value) / 1000 } }
        BasicText(Format.duration(pos * 1000), style = sub(size))
        Spacer(Modifier.weight(1f))
        BasicText(if (media.durationMs > 0) Format.duration(media.durationMs) else "Live", style = sub(size))
    }
}

/** Shuffle, previous, play/pause, next, repeat, spread across the row; shuffle and repeat greyed when the app has none. */
@Composable
internal fun Transport(media: MediaState, a: MediaActions, tile: Int, play: Int, modifier: Modifier) {
    val ink = LocalInk.current
    Row(modifier, horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        IconTile(Icons.Shuffle, size = tile, iconSize = 30, radius = tile / 2, tint = ink.silver, enabled = media.shuffle != null, active = media.shuffle == true, contentDescription = "Shuffle", onClick = a.shuffle)
        IconTile(Icons.SkipBack, size = tile, iconSize = 40, radius = tile / 2, tint = ink.silver, contentDescription = "Previous", onClick = a.prev)
        PlayPauseButton(play, media.isPlaying, 40, onClick = a.playPause)
        IconTile(Icons.SkipForward, size = tile, iconSize = 40, radius = tile / 2, tint = ink.silver, contentDescription = "Next", onClick = a.next)
        IconTile(Icons.Repeat, size = tile, iconSize = 30, radius = tile / 2, tint = ink.silver, enabled = media.repeat != null, active = media.repeat == RepeatMode.ALL || media.repeat == RepeatMode.ONE, contentDescription = "Repeat", onClick = a.repeat)
    }
}

/** "From <playlist>": the playing context, with its small cover; a tap opens it. Hidden until its name is known. */
@Composable
private fun FromChip(uri: String, picks: MusicPicks, memory: MediaMemory, openPlaylist: (OpenCollection) -> Unit) {
    val state by remember(picks, uri) { picks.collection(uri) }.collectAsStateWithLifecycle()
    val playlists by remember(picks) { picks.list(PickTab.PLAYLISTS) }.collectAsStateWithLifecycle()
    val known = (playlists as? PickList.Ready)?.items?.firstOrNull { it.key == uri }
    val ready = (state as? CollectionState.Ready)?.collection
    val title = ready?.title ?: known?.title ?: return
    val artUrl = ready?.artUrl ?: known?.artUrl
    val art = rememberCover(artUrl, FROM_ART, picks, memory.covers)
    Spacer(Modifier.height(24.px))
    Row(
        Modifier
            .semantics { contentDescription = "$FROM_PREFIX$title" }
            .tap { openPlaylist(OpenCollection(uri, title, artUrl, art)) }
            .height(52.px)
            .background(Color(0x14FFFFFF), RoundedCornerShape(26.px))
            .padding(start = 8.px, end = 16.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverBox(uri, art, FROM_ART, 8)
        Spacer(Modifier.width(12.px))
        BasicText("$FROM_PREFIX$title", style = text(20, color = Color(0xFFD8D8DC)), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(6.px))
        Icon(Icons.ChevronRight, 30, Color(0xFFD8D8DC))
    }
}

internal const val FROM_PREFIX = "From "
private const val FROM_ART = 36

/** A cover: the loaded art, else its placeholder gradient (picked from [key]). */
@Composable
internal fun CoverBox(key: String, art: ImageBitmap?, size: Int, radius: Int, modifier: Modifier = Modifier, night: Boolean = false) {
    val placeholder = remember(key) { placeholderBrush(key) }
    Box(
        modifier
            .size(size.px)
            .clip(RoundedCornerShape(radius.px))
            .background(Color(0xFF1A1A1F))
            .drawBehind { drawRect(placeholder) },
    ) {
        if (art != null) Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = if (night) 0.7f else 1f)
    }
}

// ---- The side card ----

/** The side card's rows: 84 px (art 64), 4 apart. */
private const val SIDE_ROW = 84
private const val SIDE_ROW_GAP = 4

/**
 * The side card: the next turn when navigating, the Home music card's chips (Up next, Recent, Playlists) and the chosen
 * list as full rows. A playlist row opens it on this page (chevron), an Up next row skips to it, a Recent row plays it.
 * The list scrolls the iOS way and fades out at the bottom.
 */
@Composable
private fun SideCard(
    m: MediaModel,
    picks: MusicPicks?,
    memory: MediaMemory,
    tabs: List<PickTab>,
    shown: PickTab,
    list: PickList,
    openPlaylist: (OpenCollection) -> Unit,
    modifier: Modifier,
) {
    val focus = LocalKnobFocus.current
    LaunchedEffect(picks, shown) { picks?.refresh(shown) }
    ClaCard(modifier, padding = 0) {
        val below = Tokens.USABLE_H - 24 - (if (m.nextTurn != null) NEXT_TURN_ROOM else 0)
        NextTurnChipSlot(
            m.nextTurn,
            modifier = Modifier.fillMaxSize().padding(top = 24.px),
            chipModifier = Modifier.padding(horizontal = 24.px).width((SIDE_W - 48).px),
            maxWidth = SIDE_W - 48,
            gap = 24,
        ) {
            Column(Modifier.fillMaxWidth().height(below.px)) {
                Box(Modifier.padding(start = 32.px, top = 8.px)) {
                    if (picks != null) PickChips(tabs, shown) { memory.picked = it } else BasicText(chipLabel(PickTab.UP_NEXT), style = sub(22))
                }
                Spacer(Modifier.height(16.px))
                // Clipped to the card's bottom corners: the list and its fade end there.
                Box(Modifier.fillMaxWidth().weight(1f).clip(CARD_BOTTOM)) {
                    when (list) {
                        is PickList.Ready -> if (list.items.isEmpty()) EmptyRows(shown, m.media) else {
                            Column(Modifier.fillMaxSize().iosVerticalScroll(rememberScrollState()).padding(horizontal = 16.px, vertical = 8.px)) {
                                list.items.forEachIndexed { i, pick ->
                                    PickRow(pick, picks, memory, m.night, focus.isFocused(i)) { pickAction(pick, picks, openPlaylist) }
                                    Spacer(Modifier.height(SIDE_ROW_GAP.px))
                                }
                                Spacer(Modifier.height(FADE_H.px))
                            }
                            BottomFade(Modifier.align(Alignment.BottomCenter))
                        }
                        PickList.Loading -> Column(Modifier.padding(horizontal = 32.px, vertical = 8.px)) { repeat(4) { LoadingRow() } }
                        PickList.Empty -> EmptyRows(shown, m.media)
                        PickList.NeedsSignIn -> SignInPrompt(m.moving) { picks?.signIn() }
                    }
                }
            }
        }
    }
}

/** The room the next-turn chip takes above what is below it: its 88 px and the 24 px gap. */
internal const val NEXT_TURN_ROOM = 88 + 24

/** A list that ends at its card's bottom edge is clipped to the card's rounded corners there. */
internal val CARD_BOTTOM = RoundedCornerShape(CornerSize(0f), CornerSize(0f), CornerSize(28f), CornerSize(28f))

/** The fade over the bottom of a scrolling list (it scrolls on under it). */
internal const val FADE_H = 90

@Composable
internal fun BottomFade(modifier: Modifier) {
    Box(modifier.fillMaxWidth().height(FADE_H.px).background(Brush.verticalGradient(listOf(Color(0x00111115), Color(0xF2111115)))))
}

@Composable
private fun EmptyRows(tab: PickTab, media: MediaState?) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        BasicText(if (tab == PickTab.UP_NEXT) upNextEmptyText(media) else emptyText(tab), style = sub(24), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LoadingRow() {
    Row(Modifier.height(SIDE_ROW.px), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(64.px).background(Color(0x12FFFFFF), RoundedCornerShape(12.px)))
        Spacer(Modifier.width(20.px))
        Column {
            Box(Modifier.width(220.px).height(16.px).background(Color(0x12FFFFFF), RoundedCornerShape(8.px)))
            Spacer(Modifier.height(12.px))
            Box(Modifier.width(140.px).height(14.px).background(Color(0x12FFFFFF), RoundedCornerShape(7.px)))
        }
    }
}

@Composable
private fun PickRow(pick: Pick, picks: MusicPicks?, memory: MediaMemory, night: Boolean, focused: Boolean, onClick: () -> Unit) {
    val art = if (picks != null) rememberCover(pick.artUrl, 64, picks, memory.covers) else null
    val opens = pick.kind == Pick.Kind.PLAYLIST
    Row(
        Modifier
            .semantics(mergeDescendants = true) { contentDescription = (if (opens) OPEN_PREFIX else PLAY_PREFIX) + pick.title }
            .tap(onClick = onClick)
            .focusRing(focused, 18)
            .fillMaxWidth()
            .height(SIDE_ROW.px)
            .padding(horizontal = 16.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverBox(pick.key, art, 64, 12, night = night)
        Spacer(Modifier.width(20.px))
        Column(Modifier.weight(1f)) {
            BasicText(pick.title, style = text(26, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.px))
            BasicText(pick.subtitle, style = sub(20), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (opens) Icon(Icons.ChevronRight, 30, Color(0xFF7D7D86))
    }
}

