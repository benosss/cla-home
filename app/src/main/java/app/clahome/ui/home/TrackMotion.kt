package app.clahome.ui.home

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.clahome.core.MediaState
import app.clahome.core.QueueItem
import app.clahome.ui.RecomposeProbe
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.LocalPageVisibilityScope
import app.clahome.ui.motion.MotionMode
import app.clahome.ui.motion.MotionPolicy
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.fadeTo
import app.clahome.ui.motion.leading
import app.clahome.ui.motion.motionScale
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.motion.swapAlphaIn
import app.clahome.ui.motion.swapAlphaOut
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px

/*
 * The music moments of docs/MOTION.md's catalogue, shared by Home's music card and the Media page:
 * - Track change: the artwork dissolves to the new one while it scales 0.98 to 1; title and artist slide 24 px in
 *   the skip direction (next from the right, previous from the left) and crossfade. Moving: crossfades only.
 * - Play / pause: the icon morphs (crossfade, scale 0.8 to 1) on bouncy parked, smooth moving. On Media the
 *   artwork rests at 0.92 while paused (gentle; smooth moving).
 * Every animated value is read in a layer block, so a running moment never recomposes the card.
 */

/** Which song is on the card. A change of it is a track change; artist or album filling in later is not. */
@Immutable
internal data class TrackId(val app: String, val title: String)

internal val MediaState.trackId: TrackId get() = TrackId(appPackage, title)

/** The direction of a track change: +1 next (new text from the right), -1 previous (from the left). */
internal object SkipDirection {
    const val NEXT = 1
    const val PREV = -1

    /**
     * The skip direction from [old] to [new]. The user's own transport command ([command], from [TransportIntent])
     * wins. Without one (the knob, the wheel, the app itself), the session queue tells: the new song was in the
     * old song's Up next = next; the old song is now first in Up next = previous. Ambiguous or no queue: next, the
     * direction songs naturally advance.
     */
    fun infer(old: MediaState?, new: MediaState, command: Int?): Int {
        if (command != null && command != 0) return if (command > 0) NEXT else PREV
        if (old == null) return NEXT
        val forward = old.queue.any { it.isSongOf(new) }
        val back = new.queue.firstOrNull()?.isSongOf(old) == true
        return if (back && !forward) PREV else NEXT
    }

    private fun QueueItem.isSongOf(m: MediaState): Boolean =
        title == m.title && (artist == null || m.artist == null || artist == m.artist)
}

/**
 * The last previous/next the user asked for on screen, so the track change that follows slides the right way.
 * Main thread only. A command counts for [WINDOW_MS] (the app's answer comes well within that) and only once.
 */
internal object TransportIntent {
    const val WINDOW_MS = 3_000L

    private var direction = 0
    private var atMs = 0L

    /** The user asked for the next (+1) or previous (-1) song just now. */
    fun note(direction: Int, nowMs: Long = SystemClock.uptimeMillis()) {
        this.direction = direction
        atMs = nowMs
    }

    /** The command still waiting for its track change, or null. */
    fun recent(nowMs: Long = SystemClock.uptimeMillis()): Int? = direction.takeIf { it != 0 && nowMs - atMs in 0..WINDOW_MS }

    /** A track change used it. */
    fun clear() {
        direction = 0
    }
}

/** Wraps a previous / next action so the track change it causes slides in its direction. */
internal fun skipAction(direction: Int, action: () -> Unit): () -> Unit = {
    TransportIntent.note(direction)
    action()
}

/**
 * The skip direction of the latest track change on [media] (see [SkipDirection.infer]). Worked out in the same
 * composition that sees the new song, so the text transition that starts there picks it up.
 */
@Composable
internal fun rememberSkipDirection(media: MediaState): Int {
    val last = remember { arrayOfNulls<MediaState>(1) }
    val id = media.trackId
    val direction = remember(id) {
        SkipDirection.infer(last[0]?.takeIf { it.trackId != id }, media, TransportIntent.recent())
    }
    SideEffect {
        val previous = last[0]
        if (previous != null && previous.trackId != id) TransportIntent.clear()
        last[0] = media
    }
    return direction
}

/**
 * One line of a song (title, artist or album) as AnimatedContent sees it. Equal by [text] only, so a track change
 * that keeps the line (the same artist, the same album) leaves it standing still: only lines that change move.
 */
@Stable
internal class TrackLine(val text: String, val track: TrackId) {
    override fun equals(other: Any?): Boolean = other is TrackLine && other.text == text
    override fun hashCode(): Int = text.hashCode()
    override fun toString(): String = "TrackLine($text)"
}

/**
 * A line of the song card that moves on a track change: when its text changes with the song, the old text leaves 24 px
 * the other way (exit) and the new one slides in 24 px from the skip direction (smooth), swapping in place
 * ([trackTextTransform]). The same song with the line filled in later, moving, or reduce motion: the swap in place. A
 * line whose text stays the same doesn't move at all.
 *
 * The line takes the new text's height at once (the leaving text still draws over the space it had), so a two-line
 * title turning into a one-line title moves the lines under it straight away, with the information, instead of
 * jumping when the old title has gone.
 */
@Composable
internal fun TrackLineText(text: String, track: TrackId, direction: Int, modifier: Modifier = Modifier, content: @Composable (String) -> Unit) {
    val motion = LocalMotion.current
    val currentDirection = rememberUpdatedState(direction)
    // The arriving (or resting) text's height, written while the children measure, read right after by the line.
    val arrivingHeight = remember { IntArray(1) { -1 } }
    AnimatedContent(
        targetState = TrackLine(text, track),
        modifier = modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val height = arrivingHeight[0].takeIf { it in 0..placeable.height } ?: placeable.height
            layout(placeable.width, height) { placeable.place(0, 0) }
        },
        transitionSpec = {
            trackTextTransform(motion, if (initialState.track == targetState.track) 0 else currentDirection.value)
        },
        contentAlignment = Alignment.TopStart,
        label = "track-line",
    ) { shown ->
        RecomposeProbe.Mark("TrackText")
        val visibility = transition
        Box(
            Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                if (visibility.targetState != EnterExitState.PostExit) arrivingHeight[0] = placeable.height
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            },
        ) { content(shown.text) }
    }
}

/**
 * The track-change transition for a line of text (pure, so the token and distance rules are unit-tested). The two
 * texts swap in place (Swap.kt, like the Phone page's call states): one smooth progress drives both fades, the old
 * text is gone by 35 % of it and only then does the new one fade in, so two titles are never drawn on top of each
 * other. Parked the new text slides in 24 px from the skip direction (smooth) and the old one leaves the full 24 px the
 * other way (exit), so it clearly goes. Moving or reduce motion: the same swap, in place. Every spec starts one frame
 * ahead, so the slide and the fade move together from the first frame.
 */
internal fun trackTextTransform(motion: MotionPolicy, direction: Int): ContentTransform {
    val shift = motion.trackShiftPx
    val fadeIn = fadeIn(motion.swapAlphaIn(Springs.Smooth))
    val fadeOut = fadeOut(motion.swapAlphaOut(Springs.Smooth))
    if (direction == 0 || shift == 0) return ContentTransform(fadeIn, fadeOut, sizeTransform = null)
    val sign = if (direction > 0) 1 else -1
    return ContentTransform(
        slideInHorizontally(leading(motion.intOffset(Springs.Smooth))) { sign * shift } + fadeIn,
        slideOutHorizontally(leading(motion.intOffset(Springs.Exit))) { -sign * shift } + fadeOut,
        sizeTransform = null,
    )
}

/** The artwork's scale when a new one starts to dissolve in, parked. */
internal const val ART_ENTER_SCALE = 0.98f

/** The Media page's artwork while paused (iOS Music). */
internal const val PAUSED_ART_SCALE = 0.92f

/** One artwork in the dissolve stack: the song and the image it showed. */
private class ArtLayer(val id: Long, val track: TrackId, val art: ImageBitmap?, var settled: Boolean)

/** The artworks on screen, bottom first. The bottom one is always opaque; newer ones dissolve in over it. */
private class ArtStack {
    val layers = ArrayList<ArtLayer>(3)
    private var nextId = 0L

    /** Puts [art] of [track] on top unless it already is; the very first artwork is there at once. */
    fun show(track: TrackId, art: ImageBitmap?) {
        val top = layers.lastOrNull()
        if (top != null && top.track == track && top.art === art) return
        layers += ArtLayer(nextId++, track, art, settled = top == null)
        // Bounded even under a burst of skips: the oldest layers are covered by then.
        while (layers.size > MAX_LAYERS) layers.removeAt(0)
    }

    /** [layer] is fully opaque now: everything under it is hidden, so drop it. True if anything was dropped. */
    fun settle(layer: ArtLayer): Boolean {
        layer.settled = true
        val i = layers.indexOf(layer)
        if (i <= 0) return false
        repeat(i) { layers.removeAt(0) }
        return true
    }

    private companion object {
        const val MAX_LAYERS = 4
    }
}

/**
 * The artwork of [track], dissolving to the new one on a track change (and when a song's art arrives late): the
 * new image fades in on top (smooth) while scaling 0.98 to 1, over the old one, which stays opaque until it is
 * covered. So there is no dip to the background and no double-exposed mush, and a change halfway (a quick double
 * skip, a skip back) simply dissolves on from what is on screen. Moving or reduce motion: the dissolve only.
 * [content] draws one image (or the placeholder) filling the box.
 */
@Composable
internal fun TrackArtwork(track: TrackId, art: ImageBitmap?, modifier: Modifier = Modifier, content: @Composable BoxScope.(ImageBitmap?) -> Unit) {
    val motion = LocalMotion.current
    val currentMotion = rememberUpdatedState(motion)
    val stack = remember { ArtStack() }
    val pruned = remember { mutableIntStateOf(0) }
    pruned.intValue // recompose when covered layers go
    stack.show(track, art)
    Box(modifier) {
        for (layer in stack.layers.toList()) {
            key(layer.id) {
                val progress = rememberMotionAnimatable(if (layer.settled) 1f else 0f)
                LaunchedEffect(Unit) {
                    if (!layer.settled) progress.fadeTo(1f, Springs.Smooth, currentMotion.value)
                    if (stack.settle(layer)) pruned.intValue++
                }
                val scales = motion.mode == MotionMode.FULL
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = progress.value
                            alpha = p.coerceIn(0f, 1f)
                            if (scales) {
                                val s = ART_ENTER_SCALE + (1f - ART_ENTER_SCALE) * p
                                scaleX = s
                                scaleY = s
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) { content(layer.art) }
            }
        }
    }
}

/**
 * The metal play / pause button (DESIGN: a [size] px metal circle with a [iconSize] px #0B0B0D icon), whose icon
 * morphs on a change: the new one fades in from scale 0.8 (bouncy parked, so it lands with a small overshoot;
 * smooth moving), the old one shrinks to 0.8 and fades out (exit). Same look and press feedback as MetalCircle.
 */
@Composable
internal fun PlayPauseButton(size: Int, playing: Boolean, iconSize: Int, focused: Boolean = false, onClick: () -> Unit) {
    val motion = LocalMotion.current
    Box(
        Modifier
            .tap(onClick = onClick)
            .focusRing(focused, size / 2)
            .size(size.px)
            .background(LocalInk.current.metal, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(playing, transitionSpec = { playPauseTransform(motion) }, label = "play-pause") { p ->
            Icon(
                if (p) Icons.Pause else Icons.Play,
                iconSize,
                Tokens.OnMetal,
                Modifier.semantics { contentDescription = if (p) PAUSE_LABEL else PLAY_LABEL },
            )
        }
    }
}

internal const val PLAY_LABEL = "Play"
internal const val PAUSE_LABEL = "Pause"

/** The icon morph's start scale. */
internal const val ICON_MORPH_SCALE = 0.8f

/** The play / pause icon morph (pure): bouncy in parked (the policy makes it smooth moving), exit out. */
internal fun playPauseTransform(motion: MotionPolicy): ContentTransform = ContentTransform(
    scaleIn(leading(motion.scale(Springs.Bouncy)), initialScale = ICON_MORPH_SCALE) + motion.fadeIn(Springs.Smooth),
    scaleOut(leading(motion.scale(Springs.Exit)), targetScale = ICON_MORPH_SCALE) + motion.fadeOut(Springs.Exit),
    sizeTransform = null,
)

/**
 * The Media page artwork's scale: 1 playing, 0.92 paused, on gentle parked and smooth moving (docs/MOTION.md
 * "Play / pause"). Read it in a layer block. Parked, while the page is still arriving (the artwork flight from Home)
 * the art stays at full size, so it flies as the card's art and doesn't shrink on the first frame; once the page has
 * landed it breathes down to 0.92, like iOS Music.
 */
@Composable
internal fun rememberPauseScale(playing: Boolean): State<Float> {
    val motion = LocalMotion.current
    val token = if (motion.mode == MotionMode.MOVING) Springs.Smooth else Springs.Gentle
    val page = LocalPageVisibilityScope.current
    val arriving by remember(page) {
        derivedStateOf { page != null && page.transition.targetState == EnterExitState.Visible && page.transition.currentState != EnterExitState.Visible }
    }
    val hold = motion.sharedElements && arriving
    return motionScale(if (playing || hold) 1f else PAUSED_ART_SCALE, token, "art-pause")
}

/** The key that pairs Home's music card artwork with the Media page's Now Playing artwork (the flight). */
internal const val NOW_PLAYING_ART = "now-playing-art"
