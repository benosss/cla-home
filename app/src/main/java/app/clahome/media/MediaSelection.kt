package app.clahome.media

import android.media.session.PlaybackState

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
 * Whatever is playing wins (the session first: it holds Android's audio focus, so it is what you hear). With
 * nothing playing, the one that played most recently stays; a source that never played this trip loses to one
 * that did, and the session wins a tie (it has art and controls).
 */
object SourceArbiter {
    fun choose(
        sessionHasTrack: Boolean,
        sessionPlaying: Boolean,
        sessionLastPlayingAtMs: Long?,
        btHasTrack: Boolean,
        btPlaying: Boolean,
        btLastPlayingAtMs: Long?,
    ): MediaSourceKind {
        if (sessionHasTrack && sessionPlaying) return MediaSourceKind.SESSION
        if (btHasTrack && btPlaying) return MediaSourceKind.BLUETOOTH
        if (sessionHasTrack && btHasTrack) {
            val s = sessionLastPlayingAtMs ?: Long.MIN_VALUE
            val b = btLastPlayingAtMs ?: Long.MIN_VALUE
            return if (b > s) MediaSourceKind.BLUETOOTH else MediaSourceKind.SESSION
        }
        return when {
            sessionHasTrack -> MediaSourceKind.SESSION
            btHasTrack -> MediaSourceKind.BLUETOOTH
            else -> MediaSourceKind.NONE
        }
    }
}
