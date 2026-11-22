package app.clahome.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.clahome.core.CarAudioSource
import app.clahome.core.CarState
import app.clahome.core.MediaColors
import app.clahome.core.MediaState
import app.clahome.core.MediaTargets
import app.clahome.core.Packages
import app.clahome.media.picks.MusicPicks
import app.clahome.media.picks.PickList
import app.clahome.media.picks.PickTab
import app.clahome.ui.components.IconTile
import app.clahome.ui.components.ProgressBar
import app.clahome.ui.components.VisualizerBars
import app.clahome.ui.components.tap
import app.clahome.ui.components.visualizerEnergy
import app.clahome.ui.motion.CARD_TINT_MS
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.sharedArtwork
import app.clahome.ui.motion.swapInPlace
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * The Home music card, V1 (round 3 spec section 5; the "Final Home" tab of the design doc). 560 x 672, padding 28:
 * the art (160) with the title, artist and visualiser beside it, the progress bar, the transport, then the chip
 * switcher (Up next, Recent, Playlists) over four covers. No source label. With nothing playing, the card in
 * MusicCardIdle.kt (spec section 6).
 */

/**
 * The music card. [picks] supplies the chips' lists and plays a tapped cover (media/picks; null only while no
 * implementation is wired, and then the card shows no chips). [memory] keeps the chip the owner picked for the session.
 */
@Composable
internal fun MusicCard(m: HomeModel, a: HomeActions, picks: MusicPicks?, memory: MusicCardMemory, modifier: Modifier) {
    val media = m.media
    val card = modifier.testTag(MUSIC_CARD_TAG)
    if (media == null) {
        IdleMusicCard(m, a, picks, memory, card)
        return
    }
    val colors = media.colors
    // The card lands first (900 ms) and the room's glow follows (1.5 s, BlobBackground): docs/MOTION.md "Colour".
    val motion = LocalMotion.current
    val c1 = animateColorAsState(colors.c1, motion.colorSpec(CARD_TINT_MS), label = "card-c1")
    val c2 = animateColorAsState(colors.c2, motion.colorSpec(CARD_TINT_MS), label = "card-c2")
    val shape = RoundedCornerShape(28.px)
    Box(
        card
            .songTint(c1, c2, 28f)
            .border(1.px, Color(0x1AFFFFFF), shape)
            .padding(CARD_PAD.px),
    ) {
        PlayingCard(m, media, a, c1, c2, picks, memory)
    }
}

/** The music card's test tag (the card close-up goldens). */
internal const val MUSIC_CARD_TAG = "music-card"

/** The music card's padding (spec 5). */
internal const val CARD_PAD = 28

/**
 * The background glow's colours: the song's, or with nothing playing the neutral greys of spec 6 (#4A4F5A and
 * #353943), so the room never keeps the colour of a song that has stopped.
 */
internal fun glowColors(media: MediaState?): MediaColors = media?.colors ?: NOTHING_PLAYING_COLORS

/** Nothing playing: the neutral card tint, and the grey glow blobs of spec 6. */
internal val NOTHING_PLAYING_COLORS = MediaColors.Neutral.copy(glow1 = Color(0xFF4A4F5A), glow2 = Color(0xFF353943))

/** A list that never changes, for a chip's state when no picks are wired. */
private val NO_LIST: StateFlow<PickList> = MutableStateFlow(PickList.Empty)

/** The Up next list's state, for the default chip (Up next when the queue has items). */
@Composable
internal fun rememberUpNext(picks: MusicPicks?): State<PickList> =
    remember(picks) { picks?.list(PickTab.UP_NEXT) ?: NO_LIST }.collectAsStateWithLifecycle()

@Composable
private fun PlayingCard(
    m: HomeModel,
    media: MediaState,
    a: HomeActions,
    c1: State<Color>,
    c2: State<Color>,
    picks: MusicPicks?,
    memory: MusicCardMemory,
) {
    val ink = LocalInk.current
    // The unit is only heard while the car is on AUX: say so, with the way to the car's own audio screen.
    val audioHint = carAudioHint(m.car, media)
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Artwork(m, media, a, c1)
            Spacer(Modifier.width(24.px))
            Column(Modifier.weight(1f)) {
                // On a track change the title and the artist each slide 24 px in the skip direction and swap; a line
                // that stays the same (the same artist) stands still.
                val direction = rememberSkipDirection(media)
                TrackLineText(media.title, media.trackId, direction, Modifier.fillMaxWidth()) { title ->
                    BasicText(
                        title,
                        style = text(38, FontWeight.SemiBold, letterSpacing = -0.5f),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(2.px))
                TrackLineText(media.artist.orEmpty(), media.trackId, direction, Modifier.fillMaxWidth()) { artist ->
                    BasicText(artist, style = sub(26), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(16.px))
                VisualizerOrHandoff(m, media, c1, c2)
            }
        }
        Spacer(Modifier.height(20.px))
        val now = m.nowMs
        ProgressBar(
            fraction = { if (media.durationMs > 0) media.positionAt(now.value).toFloat() / media.durationMs else 0f },
            color = ink.silver,
        )
        Spacer(Modifier.height(20.px))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(56.px, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            // The skip buttons tell the track change which way to slide.
            val prev = remember(a.prev) { skipAction(SkipDirection.PREV, a.prev) }
            val next = remember(a.next) { skipAction(SkipDirection.NEXT, a.next) }
            IconTile(Icons.SkipBack, size = 88, iconSize = 48, radius = 44, tint = ink.silver, onClick = prev)
            PlayPauseButton(92, media.isPlaying, 38, onClick = a.playPause)
            IconTile(Icons.SkipForward, size = 88, iconSize = 48, radius = 44, tint = ink.silver, onClick = next)
        }
        Spacer(Modifier.weight(1f))
        BottomArea(m, media, a, audioHint, picks, memory)
    }
}

/** Height of the card's bottom area: the chips, 16 px, and one row of 116 px covers with their text. */
private const val BOTTOM_H = CHIP_H + 16 + 116 + 8 + 2 * COVER_TITLE_LINE + 26

/**
 * The bottom of the card: the chips and their covers, or (while the car isn't on AUX) the car-audio hint in their
 * place, since nothing picked would be heard. The two swap in place in a fixed area, so nothing above moves.
 */
@Composable
private fun BottomArea(m: HomeModel, media: MediaState, a: HomeActions, audioHint: String?, picks: MusicPicks?, memory: MusicCardMemory) {
    val motion = LocalMotion.current
    AnimatedContent(
        targetState = audioHint,
        contentKey = { it != null },
        transitionSpec = { motion.swapInPlace() },
        contentAlignment = Alignment.BottomStart,
        label = "music-bottom",
        modifier = Modifier.fillMaxWidth().height(BOTTOM_H.px),
    ) { hint ->
        when {
            hint != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                CarAudioHint(hint) { a.openApp(MediaTargets.CAR_AUDIO) }
            }
            picks != null -> {
                val upNext by rememberUpNext(picks)
                val shown = shownTab(memory.picked, playing = true, queueHasItems = queueHasItems(upNext, media))
                PicksArea(
                    picks = picks,
                    tabs = tabsFor(playing = true),
                    shown = shown,
                    onPick = { memory.picked = it },
                    coverSize = 116,
                    columns = 4,
                    rows = 1,
                    gapToCovers = 16,
                    memory = memory,
                    night = m.night,
                    moving = m.moving,
                    playBadge = false,
                    reserveTitleLines = true,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            else -> Box(Modifier.fillMaxSize())
        }
    }
}

/**
 * The visualiser (22 bars, 30 tall) under the artist, or "Continued from iPhone" in its place for a few seconds after
 * a Spotify handoff (A7; the card has no source row any more). They swap in place.
 */
@Composable
private fun VisualizerOrHandoff(m: HomeModel, media: MediaState, c1: State<Color>, c2: State<Color>) {
    val motion = LocalMotion.current
    // Recomposes only when the notice flips, not on every tick.
    val handoff by remember(media) { derivedStateOf { media.showsHandoffNotice(m.nowMs.value) } }
    AnimatedContent(
        targetState = handoff,
        transitionSpec = { motion.swapInPlace() },
        contentAlignment = Alignment.CenterStart,
        label = "handoff",
        modifier = Modifier.fillMaxWidth().height(VIS_H.px),
    ) { notice ->
        if (notice) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                BasicText(HANDOFF_NOTICE, style = sub(22), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        } else {
            val energy = remember { derivedStateOf { visualizerEnergy(m.speedKmh.value) } }
            // In a Box, so the bars keep their own width inside the full-width swap area.
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                VisualizerBars(m.levels, bars = 22, barWidth = 6, maxHeight = VIS_H, energy = energy, c1 = c1, c2 = c2, modifier = Modifier.width(VIS_W.px))
            }
        }
    }
}

internal const val HANDOFF_NOTICE = "Continued from iPhone"

/** The visualiser: 22 bars of 6 px, 4 px apart, 30 tall. */
private const val VIS_H = 30
private const val VIS_W = 22 * 6 + 21 * 4

/** The artwork: 160 x 160, radius 18 (spec 5). */
private const val ART = 160

/** How long the "Opens when you're parked" hint stays on the artwork after a tap while moving. */
internal const val ART_LOCKED_HINT_MS = 2_500L

/**
 * The album art. A tap opens the song in its app ([artworkTarget]); while moving, full app screens are locked (A12),
 * so the tap shows the lock hint on the art instead ([artworkLocked]).
 */
@Composable
private fun Artwork(m: HomeModel, media: MediaState, a: HomeActions, c1: State<Color>) {
    val ink = LocalInk.current
    val artShape = RoundedCornerShape(18.px)
    val locked = artworkLocked(media.appPackage, m.moving)
    var lockedTapped by remember { mutableStateOf(false) }
    val animate = LocalAnimate.current
    LaunchedEffect(lockedTapped, animate) {
        // Screenshot tests (no animation) keep the hint up so it can be captured.
        if (lockedTapped && animate) {
            delay(ART_LOCKED_HINT_MS)
            lockedTapped = false
        }
    }
    Box(
        Modifier
            .semantics { contentDescription = "Open ${media.appLabel}" }
            .tap { if (locked) lockedTapped = true else a.openApp(artworkTarget(media.appPackage)) }
            .size(ART.px)
            // Flies into the Media page's Now Playing artwork and back (parked; a crossfade while moving).
            .sharedArtwork(NOW_PLAYING_ART)
            // Soft shadow in c1; the colour is read in the layer block so the crossfade doesn't recompose.
            .graphicsLayer {
                shadowElevation = 28f
                shape = artShape
                clip = true
                ambientShadowColor = c1.value
                spotShadowColor = c1.value
            }
            .background(Color(0xFF1A1A1F)),
        contentAlignment = Alignment.Center,
    ) {
        // A track change dissolves to the new artwork (scale 0.98 to 1).
        TrackArtwork(media.trackId, media.art, Modifier.fillMaxSize()) { art ->
            if (art != null) {
                Image(
                    bitmap = art,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = if (m.night) 0.7f else 1f,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(Icons.Music, 56, ink.silver.copy(alpha = 0.35f))
            }
        }
        if (locked && lockedTapped) {
            Column(
                Modifier.fillMaxSize().background(Color(0xB30A0A0C)).padding(horizontal = 8.px),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Lock, 28, ink.silver)
                Spacer(Modifier.height(8.px))
                BasicText(
                    ARTWORK_LOCKED_HINT,
                    style = text(20, FontWeight.SemiBold).copy(textAlign = TextAlign.Center),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The lock hint on the artwork while moving (the same words as the idle card's locked app buttons). */
internal const val ARTWORK_LOCKED_HINT = "Opens when you're parked"

/** "The car is on Radio…" with the button to the car's own audio screen, where the owner picks AUX. */
@Composable
private fun CarAudioHint(message: String, onOpen: () -> Unit) {
    val ink = LocalInk.current
    val shape = RoundedCornerShape(20.px)
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0x0FFFFFFF), shape)
            .border(1.px, Tokens.Warning.copy(alpha = 0.45f), shape)
            .padding(horizontal = 18.px, vertical = 14.px),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.VolumeMute, 28, Tokens.Warning)
            Spacer(Modifier.width(12.px))
            BasicText(message, style = text(22, FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(12.px))
        Row(
            Modifier
                .tap(onClick = onOpen)
                .fillMaxWidth()
                .height(80.px)
                .background(Tokens.Button, RoundedCornerShape(24.px)),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Radio, 28, ink.silver)
            Spacer(Modifier.width(12.px))
            BasicText(CAR_AUDIO_BUTTON, style = text(24, FontWeight.SemiBold))
        }
    }
}

internal const val CAR_AUDIO_BUTTON = "Open the car's radio"

/**
 * The music card's car-audio hint, or null. The unit's sound only reaches the speakers while the car's own audio
 * system is on AUX, so while something plays on the unit and the car reports another source, the card says which one.
 * No hint while paused, on AUX, for a source we can't name (unknown code, or a code that names a screen rather than a
 * source), or while the car data is stale (the source may have changed since).
 */
internal fun carAudioHint(car: CarState, media: MediaState?): String? {
    if (media == null || !media.isPlaying || car.stale) return null
    val source = car.audioSource ?: return null
    return when {
        source == CarAudioSource.AUX -> null
        source == CarAudioSource.POWER_OFF -> "The car's audio is off. Switch it to AUX to hear this."
        else -> source.label?.let { "The car is on $it. Switch it to AUX to hear this." }
    }
}

/**
 * What a tap on the artwork opens: the app playing (at the current song, see `MediaRepository.openApp`), or for the
 * phone's Bluetooth audio the stock BT music screen.
 */
internal fun artworkTarget(pkg: String): String = if (isBluetoothSource(pkg)) Packages.BT_AUDIO else pkg

/**
 * The artwork tap is locked while moving (A12: full app screens only when parked), except for the stock BT music
 * screen (a car driving UI, like the Media page's Bluetooth source) and CarPlay (owner decision).
 */
internal fun artworkLocked(pkg: String, moving: Boolean): Boolean =
    moving && !isBluetoothSource(pkg) && pkg != Packages.ZLINK
