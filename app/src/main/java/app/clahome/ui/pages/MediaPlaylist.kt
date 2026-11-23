package app.clahome.ui.pages

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.clahome.core.MediaState
import app.clahome.core.Packages
import app.clahome.media.picks.CollectionMapping
import app.clahome.media.picks.CollectionState
import app.clahome.media.picks.MusicPicks
import app.clahome.media.picks.PickList
import app.clahome.media.picks.PickTab
import app.clahome.media.picks.PicksMapping
import app.clahome.media.picks.PlayingContext
import app.clahome.media.picks.Song
import app.clahome.media.picks.SongCollection
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.NextTurnChipSlot
import app.clahome.ui.components.ProgressVisualizer
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.components.visualizerEnergy
import app.clahome.ui.home.SignInPrompt
import app.clahome.ui.home.TrackArtwork
import app.clahome.ui.home.collectionArtKey
import app.clahome.ui.home.rememberCover
import app.clahome.ui.home.trackId
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionMode
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.animateToLeading
import app.clahome.ui.motion.rememberIosFlingBehavior
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.motion.rubberBand
import app.clahome.ui.motion.sharedArtwork
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import kotlinx.coroutines.delay
import kotlin.random.Random

/*
 * The Media page with a playlist or album open (mock-up docs/mocks/media-v4/a.html): the playlist card (header, songs in
 * two columns) and the compact player with the next turn and Up next.
 */

/** Spotify's green: the Play pill, the playing row's title and equaliser. */
private val GREEN = Tokens.SpotifyGreen

/** The playing row's tint: green 10 %. */
private val PLAYING_TINT = Color(0x1A1ED760)

private val MUTED = Color(0xFF7D7D86)

@Composable
internal fun PlaylistView(
    m: MediaModel,
    a: MediaActions,
    picks: MusicPicks?,
    memory: MediaMemory,
    open: OpenCollection,
    state: CollectionState,
    playing: PlayingContext?,
    onBack: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        PlaylistCard(m, picks, memory, open, state, playing, onBack, Modifier.offset(MAIN_X.px, Tokens.PAD.px).size(PLAYLIST_W.px, Tokens.USABLE_H.px))
        MiniPlayer(m, a, picks, memory, Modifier.offset(MINI_X.px, Tokens.PAD.px).size(MINI_W.px, Tokens.USABLE_H.px))
    }
}

/** "PLAYLIST" or "ALBUM", over the title. */
internal fun kicker(uri: String): String = if (CollectionMapping.parse(uri)?.first == SongCollection.Kind.ALBUM) "ALBUM" else "PLAYLIST"

/** The song highlighted as playing: Spotify plays it (by uri in this context, else by the song the car shows). */
internal fun playingIndex(songs: List<Song>, uri: String, media: MediaState?, playing: PlayingContext?): Int {
    if (media == null || media.appPackage != Packages.SPOTIFY) return -1
    val trackUri = playing?.trackUri?.takeIf { playing.contextUri == uri }
    return CollectionMapping.targetIndex(songs, trackUri, media.title, media.artist)
}

internal const val PLAY_ALL = "Play"
internal const val SHUFFLE_ALL = "Shuffle play"
internal const val BACK_TO_NOW_PLAYING = "Now playing"

@Composable
private fun PlaylistCard(
    m: MediaModel,
    picks: MusicPicks?,
    memory: MediaMemory,
    open: OpenCollection,
    state: CollectionState,
    playing: PlayingContext?,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val ready = (state as? CollectionState.Ready)?.collection
    val motion = LocalMotion.current
    val shift = motion.pageShiftPx
    ClaCard(modifier, padding = 0) {
        // The header: the cover (flown in from Home's cover, parked), the kicker, title, meta line and the buttons.
        Row(Modifier.offset(32.px, 32.px).height(HEADER_ART.px).width((PLAYLIST_W - 64).px)) {
            val artUrl = ready?.artUrl ?: open.artUrl
            val art = if (picks != null) rememberCover(artUrl, HEADER_ART, picks, memory.covers, seed = open.seed) else open.seed
            CoverBox(open.uri, art, HEADER_ART, 20, Modifier.sharedArtwork(collectionArtKey(open.uri)), night = m.night)
            Spacer(Modifier.width(32.px))
            val text = rememberReveal(0)
            val buttons = rememberReveal(1)
            Column(Modifier.weight(1f).height(HEADER_ART.px), verticalArrangement = Arrangement.Center) {
                Column(Modifier.graphicsLayer { alpha = text.value; translationY = (1f - text.value) * shift }) {
                    BasicText(kicker(open.uri), style = sub(18, FontWeight.SemiBold).copy(letterSpacing = text(18, letterSpacing = 2f).letterSpacing), maxLines = 1)
                    Spacer(Modifier.height(4.px))
                    BasicText(
                        ready?.title ?: open.title.orEmpty(),
                        style = text(52, FontWeight.Bold, letterSpacing = -1f).copy(lineHeight = text(60).fontSize),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // Leaves room for the back chip on the right.
                        modifier = Modifier.padding(end = 220.px),
                    )
                    Spacer(Modifier.height(6.px))
                    BasicText(ready?.let(CollectionMapping::meta).orEmpty(), style = sub(22), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(20.px))
                Row(Modifier.graphicsLayer { alpha = buttons.value; translationY = (1f - buttons.value) * shift }, verticalAlignment = Alignment.CenterVertically) {
                    val songs = ready?.songs.orEmpty()
                    val can = picks != null && songs.isNotEmpty()
                    PlayPill(enabled = can) { picks?.playInContext(open.uri, null, shuffle = false) }
                    Spacer(Modifier.width(16.px))
                    Box(
                        Modifier
                            .semantics { contentDescription = SHUFFLE_ALL }
                            .tap(enabled = can) { picks?.playInContext(open.uri, songs[Random.nextInt(songs.size)].uri, shuffle = true) }
                            .size(64.px)
                            .background(Color(0x1AFFFFFF), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Shuffle, 30, LocalInk.current.silver.copy(alpha = if (can) 1f else 0.4f))
                    }
                }
            }
        }
        BackChip(onBack, Modifier.align(Alignment.TopEnd).offset((-32).px, 32.px))

        // The songs: two columns from 252 px down (the viewport reaches 8 px further out for the knob's ring).
        Box(Modifier.offset(0.px, (LIST_TOP - LIST_BLEED).px).fillMaxWidth().height((Tokens.USABLE_H - LIST_TOP + LIST_BLEED).px).clip(CARD_BOTTOM)) {
            when (state) {
                is CollectionState.Ready -> if (state.collection.songs.isEmpty()) {
                    Message(if (state.collection.complete) "No songs in this ${kicker(open.uri).lowercase()}" else "")
                } else {
                    SongList(m, picks, memory, state.collection, playingIndex(state.collection.songs, open.uri, m.media, playing))
                }
                CollectionState.Loading -> LoadingSongs()
                CollectionState.NeedsSignIn -> SignInPrompt(m.moving) { picks?.signIn() }
                is CollectionState.Unavailable -> Message(unavailableText(state.reason, open.uri))
            }
        }
    }
}

/** What the list says when the playlist can't load (signed out has the sign-in prompt instead). */
internal fun unavailableText(reason: CollectionState.Reason, uri: String): String {
    val what = kicker(uri).lowercase()
    return when (reason) {
        CollectionState.Reason.OFFLINE -> "Offline: the $what loads when the connection is back"
        CollectionState.Reason.NOT_FOUND -> "Spotify can't open this $what"
        CollectionState.Reason.ERROR -> "Couldn't load this $what. Try again in a moment"
    }
}

private const val HEADER_ART = CollectionMapping.HEADER_ART_PX
private const val LIST_TOP = 252

/** How far the list's viewport reaches past its rows: room for the 6 px knob ring. */
private const val LIST_BLEED = 8

/** A song cell: 76 px, 4 apart; each column 524 px with 16 between (20 px in from the card). */
private const val ROW_H = 76
private const val ROW_STEP = ROW_H + 4
private const val CELL_W = 524
private const val COLUMN_GAP = 16
private const val LIST_SIDE = 20

@Composable
private fun Message(line: String) {
    Box(Modifier.fillMaxSize().padding(bottom = 80.px), contentAlignment = Alignment.Center) {
        BasicText(line, style = sub(24).copy(textAlign = TextAlign.Center), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlayPill(enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .semantics(mergeDescendants = true) { contentDescription = PLAY_ALL }
            .tap(enabled = enabled, onClick = onClick)
            .height(64.px)
            .background(GREEN.copy(alpha = if (enabled) 1f else 0.4f), RoundedCornerShape(32.px))
            .padding(start = 24.px, end = 32.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Play, 30, Tokens.OnMetal)
        Spacer(Modifier.width(8.px))
        BasicText(PLAY_ALL, style = text(24, FontWeight.Bold, color = Tokens.OnMetal), modifier = Modifier.clearAndSetSemantics {})
    }
}

@Composable
private fun BackChip(onBack: () -> Unit, modifier: Modifier) {
    val ink = LocalInk.current
    Row(
        modifier
            .semantics(mergeDescendants = true) { contentDescription = BACK_TO_NOW_PLAYING }
            .tap(onClick = onBack)
            .height(56.px)
            .background(Color(0x1AFFFFFF), RoundedCornerShape(28.px))
            .padding(start = 16.px, end = 24.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Back, 30, ink.silver)
        Spacer(Modifier.width(6.px))
        BasicText(BACK_TO_NOW_PLAYING, style = text(22, FontWeight.SemiBold, color = ink.silver), modifier = Modifier.clearAndSetSemantics {})
    }
}

/**
 * The songs in two columns, column-major in blocks of five rows (1-5 left, 6-10 right, 11-15 left...), both columns
 * scrolling together the iOS way. Opened at the playing song's row; the first rows on screen rise 24 px and fade in, 30
 * ms apart (at most four staggered; moving: a crossfade). The knob's ring keeps itself on screen.
 */
@Composable
private fun SongList(m: MediaModel, picks: MusicPicks?, memory: MediaMemory, c: SongCollection, playingIndex: Int) {
    val motion = LocalMotion.current
    val focus = LocalKnobFocus.current
    val count = c.songs.size
    val rows = CollectionMapping.rowCount(count)
    val firstRow = remember { CollectionMapping.scrollRow(playingIndex).coerceAtMost((rows - VISIBLE_ROWS).coerceAtLeast(0)) }
    val state = rememberLazyListState(initialFirstVisibleItemIndex = firstRow)
    val revealed = remember { HashSet<Int>() }
    // The knob's ring walks the songs by number; the list follows it a row at a time.
    val focused = focus.index.takeIf { it in 0 until count }
    LaunchedEffect(focused) {
        val i = focused ?: return@LaunchedEffect
        val row = CollectionMapping.rowOf(i)
        val first = state.firstVisibleItemIndex
        val wanted = when {
            row < first || (row == first && state.firstVisibleItemScrollOffset > 0) -> row
            row > first + VISIBLE_ROWS - 1 -> row - VISIBLE_ROWS + 1
            else -> return@LaunchedEffect
        }
        val delta = (wanted - first) * ROW_STEP - state.firstVisibleItemScrollOffset
        state.animateScrollBy(delta.toFloat(), motion.offset(Springs.Snappy))
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = state,
            modifier = Modifier.rubberBand().fillMaxSize(),
            contentPadding = PaddingValues(start = (LIST_SIDE - LIST_BLEED).px, end = (LIST_SIDE - LIST_BLEED).px, top = LIST_BLEED.px, bottom = FADE_H.px),
            flingBehavior = rememberIosFlingBehavior(),
        ) {
            items(rows, key = { it }) { row ->
                val reveal = rememberReveal(row - firstRow, enabled = remember { row - firstRow in 0 until VISIBLE_ROWS && revealed.add(row) })
                Row(
                    Modifier
                        .padding(start = LIST_BLEED.px, end = LIST_BLEED.px)
                        .height(ROW_STEP.px)
                        .graphicsLayer { alpha = reveal.value; translationY = (1f - reveal.value) * motion.pageShiftPx },
                    horizontalArrangement = Arrangement.spacedBy(COLUMN_GAP.px),
                ) {
                    for (column in 0..1) {
                        val i = CollectionMapping.songAt(row, column, count)
                        if (i < 0) {
                            Spacer(Modifier.width(CELL_W.px))
                        } else {
                            val song = c.songs[i]
                            SongCell(m, picks, memory, song, i, playing = i == playingIndex, focused = focus.isFocused(i)) {
                                picks?.playInContext(c.uri, song.uri)
                            }
                        }
                    }
                }
            }
        }
        BottomFade(Modifier.align(Alignment.BottomCenter))
    }
}

/** Rows on screen at once. */
private const val VISIBLE_ROWS = CollectionMapping.ROWS_PER_BLOCK

/**
 * One song: its number (the green equaliser instead while it plays), art, title and artist, length. The playing song's
 * row is tinted green and its title green; the tint, title and equaliser crossfade in and out (smooth).
 */
@Composable
private fun SongCell(m: MediaModel, picks: MusicPicks?, memory: MediaMemory, song: Song, index: Int, playing: Boolean, focused: Boolean, onClick: () -> Unit) {
    val on by animateFloatAsState(if (playing) 1f else 0f, LocalMotion.current.fade(Springs.Smooth), label = "playing-row")
    val ink = LocalInk.current
    val art = if (picks != null) rememberCover(song.artUrl, CollectionMapping.ROW_ART_PX, picks, memory.covers) else null
    Row(
        Modifier
            .semantics(mergeDescendants = true) { contentDescription = "Play ${song.title}" }
            .tap(onClick = onClick)
            .focusRing(focused, 18)
            .width(CELL_W.px)
            .height(ROW_H.px)
            .drawBehind { if (on > 0f) drawRoundRect(PLAYING_TINT, cornerRadius = CornerRadius(18f), alpha = on) }
            .padding(horizontal = 12.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(44.px), contentAlignment = Alignment.Center) {
            BasicText(
                "${index + 1}",
                style = text(22, color = MUTED),
                maxLines = 1,
                modifier = Modifier.graphicsLayer { alpha = 1f - on },
            )
            if (playing || on > 0f) Equaliser(m.levels, Modifier.graphicsLayer { alpha = on })
        }
        Spacer(Modifier.width(8.px))
        CoverBox(song.uri, art, CollectionMapping.ROW_ART_PX, 10, night = m.night)
        Spacer(Modifier.width(16.px))
        Column(Modifier.weight(1f)) {
            Box {
                BasicText(song.title, style = text(26, FontWeight.SemiBold, color = ink.primary), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.graphicsLayer { alpha = 1f - on })
                BasicText(song.title, style = text(26, FontWeight.SemiBold, color = GREEN), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {}.graphicsLayer { alpha = on })
            }
            Spacer(Modifier.height(2.px))
            BasicText(song.artist, style = sub(20), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BasicText(CollectionMapping.duration(song.durationMs), style = sub(22).copy(textAlign = TextAlign.End), maxLines = 1, modifier = Modifier.width(64.px))
    }
}

/** The playing song's three green bars, following the music's levels (read while drawing: no recomposition). */
@Composable
private fun Equaliser(levels: State<FloatArray>, modifier: Modifier) {
    Box(
        modifier.size(25.px, 26.px).drawBehind {
            val l = levels.value
            val bw = 5f
            val gap = 4f
            for (i in 0 until 3) {
                val band = if (l.isEmpty()) 0.4f else l[(i * 7 + 2).coerceAtMost(l.lastIndex)].coerceIn(0f, 1f)
                val h = size.height * (0.3f + 0.7f * band)
                drawRoundRect(GREEN, Offset(i * (bw + gap), size.height - h), Size(bw, h), CornerRadius(2f))
            }
        },
    )
}

@Composable
private fun LoadingSongs() {
    Row(Modifier.padding(start = LIST_SIDE.px, top = LIST_BLEED.px), horizontalArrangement = Arrangement.spacedBy(COLUMN_GAP.px)) {
        repeat(2) {
            Column(Modifier.width(CELL_W.px)) {
                repeat(VISIBLE_ROWS) {
                    Row(Modifier.height(ROW_STEP.px).padding(start = 64.px), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(56.px).background(LOADING, RoundedCornerShape(10.px)))
                        Spacer(Modifier.width(16.px))
                        Column {
                            Box(Modifier.width(200.px).height(16.px).background(LOADING, RoundedCornerShape(8.px)))
                            Spacer(Modifier.height(10.px))
                            Box(Modifier.width(120.px).height(14.px).background(LOADING, RoundedCornerShape(7.px)))
                        }
                    }
                }
            }
        }
    }
}

private val LOADING = Color(0x12FFFFFF)

/**
 * A rise and fade on opening ([order]: its place in the stagger). Starts shown when [enabled] is false (a row scrolled
 * back into view), in screenshot tests and with nothing to animate; moving it is a plain crossfade (no travel, no stagger).
 */
@Composable
private fun rememberReveal(order: Int, enabled: Boolean = true): State<Float> {
    val motion = LocalMotion.current
    val p = rememberMotionAnimatable(if (enabled && motion.mode != MotionMode.NONE) 0f else 1f)
    LaunchedEffect(Unit) {
        if (p.value >= 1f) return@LaunchedEffect
        delay(motion.staggerMs(order))
        p.animateToLeading(1f, motion.fade(Springs.Smooth))
    }
    return p.asState()
}

// ---- The compact player ----

/**
 * The compact player beside an open playlist: the next turn, the art (152) with title and artist, the visualiser, the
 * progress, the transport and the next song.
 */
@Composable
private fun MiniPlayer(m: MediaModel, a: MediaActions, picks: MusicPicks?, memory: MediaMemory, modifier: Modifier) {
    val ink = LocalInk.current
    ClaCard(modifier, padding = 0) {
        val media = m.media
        NextTurnChipSlot(
            m.nextTurn,
            modifier = Modifier.fillMaxSize().padding(top = 24.px),
            chipModifier = Modifier.padding(horizontal = 24.px).width((MINI_W - 48).px),
            maxWidth = MINI_W - 48,
            gap = 24,
        ) {
            Box(Modifier.fillMaxWidth().height((Tokens.USABLE_H - 24 - (if (m.nextTurn != null) NEXT_TURN_ROOM else 0)).px)) {
                if (media == null) {
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Icon(Icons.Music, 56, ink.silver.copy(alpha = 0.5f))
                        Spacer(Modifier.height(16.px))
                        BasicText("Nothing playing", style = text(30, FontWeight.SemiBold))
                    }
                    return@Box
                }
                val inner = MINI_W - 48
                Row(Modifier.offset(24.px, 0.px).width(inner.px).height(MINI_ART.px), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(MINI_ART.px).clip(RoundedCornerShape(18.px)).background(Color(0xFF1A1A1F)), contentAlignment = Alignment.Center) {
                        TrackArtwork(media.trackId, media.art, Modifier.fillMaxSize()) { art ->
                            if (art != null) {
                                androidx.compose.foundation.Image(art, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop, alpha = if (m.night) 0.7f else 1f)
                            } else {
                                Icon(Icons.Music, 56, ink.silver.copy(alpha = 0.35f))
                            }
                        }
                    }
                    Spacer(Modifier.width(24.px))
                    Column(Modifier.weight(1f)) {
                        BasicText(media.title, style = text(34, FontWeight.Bold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.px))
                        BasicText(media.artist.orEmpty(), style = sub(22), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val energy = remember { derivedStateOf { visualizerEnergy(m.speedKmh.value) } }
                val now = m.nowMs
                val fraction = { if (media.durationMs > 0) media.positionAt(now.value).toFloat() / media.durationMs else 0f }
                ProgressVisualizer(
                    m.levels, bars = 30, barWidth = 9, maxHeight = 48, energy = energy, color = rememberArtColor(media), played = fraction,
                    modifier = Modifier.offset(24.px, 176.px).width(inner.px),
                    dim = if (m.night) 0.8f else 1f,
                )
                SeekBar(m, media, a, fraction, Modifier.offset(24.px, (247 - SEEK_TARGET_PX / 2).px).width(inner.px))
                if (media.appPackage != Packages.BT_AUDIO) Times(media, now, 20, Modifier.offset(24.px, 262.px).width(inner.px))
                Transport(media, a, tile = 72, play = 96, modifier = Modifier.offset(24.px, 300.px).size(inner.px, 96.px))
                UpNextLine(m, picks, memory, Modifier.offset(24.px, 424.px).width(inner.px))
            }
        }
    }
}

private const val MINI_ART = 152

/** "Up next" and the next song (a tap skips to it), from the session's queue; nothing when there is none. */
@Composable
private fun UpNextLine(m: MediaModel, picks: MusicPicks?, memory: MediaMemory, modifier: Modifier) {
    val fromPicks = picks?.let { p -> remember(p) { p.list(PickTab.UP_NEXT) }.collectAsStateWithLifecycle().value }
    val next = (fromPicks as? PickList.Ready)?.items?.firstOrNull() ?: PicksMapping.upNext(m.media?.queue.orEmpty()).firstOrNull()
    Column(modifier) {
        BasicText("Up next", style = sub(20, FontWeight.SemiBold))
        Spacer(Modifier.height(12.px))
        if (next == null) {
            BasicText(upNextEmptyText(m.media), style = sub(22), maxLines = 1, overflow = TextOverflow.Ellipsis)
            return@Column
        }
        val art = if (picks != null) rememberCover(next.artUrl, 56, picks, memory.covers) else null
        Row(
            Modifier
                .semantics(mergeDescendants = true) { contentDescription = "Play ${next.title}" }
                .tap { picks?.play(next) }
                .fillMaxWidth()
                .height(56.px),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverBox(next.key, art, 56, 12, night = m.night)
            Spacer(Modifier.width(16.px))
            Column(Modifier.weight(1f)) {
                BasicText(next.title, style = text(26, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicText(next.subtitle, style = sub(20), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
