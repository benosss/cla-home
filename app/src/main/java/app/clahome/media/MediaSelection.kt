package app.clahome.media

import android.media.session.PlaybackState
import app.clahome.core.MediaColors
import app.clahome.core.MediaState
import app.clahome.core.Packages
import app.clahome.media.bt.BtAudioState

/** What the picker needs to know about one media session, most recently active first (as the system lists them). */
data class SessionSnapshot<K>(val key: K, val playbackState: Int?, val hasTrack: Boolean)

/**
 * Which Android media session is "now playing" (REQUIREMENTS D1). Pure, unit-tested.
 *
 * 1. A session that is playing (or about to: buffering, connecting, skipping). If the current one is among
 *    them it stays, so a brief buffer on track change never flips the card to another app.
 * 2. Otherwise the current one, while it still has a track (a paused Spotify stays on the card).
 * 3. Otherwise the most recent session with a track.
 */
object SessionPicker {
    private val ACTIVE_STATES = setOf(
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_FAST_FORWARDING,
        PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_SKIPPING_TO_NEXT,
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
    )

    /** Playing, or in a transient state on the way to playing. */
    fun isActive(playbackState: Int?): Boolean = playbackState in ACTIVE_STATES

    fun <K> pick(sessions: List<SessionSnapshot<K>>, current: K?): K? {
        val withTrack = sessions.filter { it.hasTrack }
        val active = withTrack.filter { isActive(it.playbackState) }
        if (active.isNotEmpty()) {
            return active.firstOrNull { it.key == current }?.key
                ?: active.firstOrNull { it.playbackState == PlaybackState.STATE_PLAYING }?.key
                ?: active.first().key
        }
        withTrack.firstOrNull { it.key == current }?.let { return it.key }
        return withTrack.firstOrNull()?.key
    }
}

/** The two places music comes from: an Android media session on the unit, or the phone over the stock BT module. */
enum class MediaSourceKind { SESSION, BLUETOOTH, NONE }

/**
 * Chooses between the picked Android session and Bluetooth audio (REQUIREMENTS D1/D5, B10). Pure, unit-tested.
 *
 * 1. A session that is playing wins: it holds Android's audio focus, so it is what you hear.
 * 2. Otherwise Bluetooth that is playing, with or without track info. The phone's module doesn't always send the
 *    track (seen on the car: an iPhone playing over the unit's phone Bluetooth, `MB` / `MU3` frames but never an `MI`
 *    one), and a paused session on the unit must not keep the card from what the driver is hearing.
 * 3. With nothing playing, the source that played most recently stays (pausing from the card never flips it to the
 *    other source). Bluetooth counts while it is connected and has a track or played since the app started; a
 *    source that never played loses to one that did, and the session wins a tie (it has art and controls).
 */
object SourceArbiter {
    fun choose(
        sessionHasTrack: Boolean,
        sessionPlaying: Boolean,
        sessionLastPlayingAtMs: Long?,
        btConnected: Boolean,
        btHasTrack: Boolean,
        btPlaying: Boolean,
        btLastPlayingAtMs: Long?,
    ): MediaSourceKind {
        if (sessionHasTrack && sessionPlaying) return MediaSourceKind.SESSION
        if (btConnected && btPlaying) return MediaSourceKind.BLUETOOTH
        val btShown = btConnected && (btHasTrack || btLastPlayingAtMs != null)
        if (sessionHasTrack && btShown) {
            val s = sessionLastPlayingAtMs ?: Long.MIN_VALUE
            val b = btLastPlayingAtMs ?: Long.MIN_VALUE
            return if (b > s) MediaSourceKind.BLUETOOTH else MediaSourceKind.SESSION
        }
        return when {
            sessionHasTrack -> MediaSourceKind.SESSION
            btShown -> MediaSourceKind.BLUETOOTH
            else -> MediaSourceKind.NONE
        }
    }

    fun choose(sessionHasTrack: Boolean, sessionPlaying: Boolean, sessionLastPlayingAtMs: Long?, bt: BtAudioState): MediaSourceKind =
        choose(sessionHasTrack, sessionPlaying, sessionLastPlayingAtMs, bt.connected, bt.hasTrack, bt.playing, bt.lastPlayingAtMs)
}

/**
 * The phone's Bluetooth audio as the music card shows it: track and artist when the module sends them (`MI`), and
 * until then "iPhone" over "Bluetooth audio · Playing" (or "Paused"), so the card and its play/pause/skip work from
 * the first `MB`. No art and no position: the module reports neither.
 */
internal fun bluetoothMedia(b: BtAudioState, nowMs: Long): MediaState {
    val title = b.title?.takeIf { it.isNotBlank() }
    return MediaState(
        appPackage = Packages.BT_AUDIO,
        appLabel = BtCardText.LABEL,
        title = title ?: BtCardText.DEVICE,
        artist = if (title != null) b.artist else "${BtCardText.AUDIO} · ${if (b.playing) BtCardText.PLAYING else BtCardText.PAUSED}",
        album = null,
        art = null,
        durationMs = 0L,
        positionMs = 0L,
        positionUpdatedAtMs = nowMs,
        isPlaying = b.playing,
        playbackSpeed = 0f,
        colors = MediaColors.Neutral,
    )
}

/** Fixed texts of the Bluetooth card (the module's device name is never shown: it can carry the owner's name). */
internal object BtCardText {
    const val LABEL = "Bluetooth"
    const val DEVICE = "iPhone"
    const val AUDIO = "Bluetooth audio"
    const val PLAYING = "Playing"
    const val PAUSED = "Paused"
}
