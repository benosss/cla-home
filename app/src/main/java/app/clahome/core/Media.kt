package app.clahome.core

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Album-art colours. Already contrast-safe when they reach the UI: the media builder clamps them so the
 * tint behind text stays dark (relative luminance <= 0.06 at the alpha the UI uses). Text is never tinted.
 */
@Immutable
/**
 * Song colours (REQUIREMENTS A3, D2). [c1]/[c2] tint the music card and its visualiser: clamped so the tint behind
 * text stays dark. [glow1]/[glow2] colour the background glow, which never sits behind text on the music card (it
 * is opaque there) and only shows through the 86 % opaque cards elsewhere, so they keep their hue at a visible
 * brightness. With no song, the neutral greys.
 */
data class MediaColors(val c1: Color, val c2: Color, val glow1: Color = c1, val glow2: Color = c2) {
    companion object {
        val Neutral = MediaColors(Color(0xFF3A3B40), Color(0xFF1E1F23))
    }
}

/** One "Up next" entry from the session queue. */
@Immutable
data class QueueItem(
    val title: String,
    val artist: String?,
    val art: ImageBitmap? = null,
    /** The session's queue id (`MediaSession.QueueItem.queueId`), for [MediaRepository.skipToQueueItem]; [NO_ID] = not playable. */
    val id: Long = NO_ID,
    /**
     * The item's art on an allowlisted image CDN (HTTPS) when the app shares a URL instead of a bitmap; loaded by the
     * music card's cover cache. [art] wins when both are set.
     */
    val artUrl: String? = null,
) {
    val playable: Boolean get() = id != NO_ID

    companion object {
        /** Same value as `MediaSession.QueueItem.UNKNOWN_ID`. */
        const val NO_ID = -1L
    }
}

/** Pseudo packages [MediaRepository.openApp] understands besides real apps (see also `Packages.BT_AUDIO`). */
object MediaTargets {
    /** The car's own audio: the stock launcher's original-screen hook (Audio 20 radio), where the source is switched. */
    const val CAR_AUDIO = "app.clahome.source.car_audio"
}

enum class RepeatMode { OFF, ALL, ONE }

/** The active media session (the one playing, else the most recent). */
@Immutable
data class MediaState(
    val appPackage: String,
    val appLabel: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val art: ImageBitmap?,
    /** 0 when unknown (live streams). */
    val durationMs: Long,
    /** Position at [positionUpdatedAtMs]; use [positionAt] to extrapolate. */
    val positionMs: Long,
    val positionUpdatedAtMs: Long,
    val isPlaying: Boolean,
    val playbackSpeed: Float = 1f,
    val colors: MediaColors = MediaColors.Neutral,
    /** Show "Continued from iPhone" while [Clock.nowMs] < this. */
    val handoffNoticeUntilMs: Long = 0L,
    /** Up next: the session queue after the current item, at most a few entries. */
    val queue: List<QueueItem> = emptyList(),
    /** The app shares a queue at all; false = "the app doesn't share its queue" (true with an empty [queue] = end of it). */
    val queueShared: Boolean = queue.isNotEmpty(),
    /** null = unknown / not controllable for this app. */
    val shuffle: Boolean? = null,
    val repeat: RepeatMode? = null,
    val liked: Boolean? = null,
) {
    fun positionAt(nowMs: Long): Long {
        if (!isPlaying) return positionMs
        val p = positionMs + ((nowMs - positionUpdatedAtMs) * playbackSpeed).toLong()
        return if (durationMs > 0) p.coerceIn(0L, durationMs) else p.coerceAtLeast(0L)
    }

    fun showsHandoffNotice(nowMs: Long): Boolean = nowMs < handoffNoticeUntilMs
}

/**
 * Now playing + transport. All commands are fire-and-forget, safe to call from the main thread;
 * implementations do binder/IO work off the main thread.
 */
interface MediaRepository {
    /** null = nothing playing (no media session): the UI shows its empty state. */
    val state: StateFlow<MediaState?>

    fun next()

    fun previous()

    fun playPause()

    fun seekTo(positionMs: Long)

    /**
     * Opens (or brings forward) a media app, e.g. [Packages.SPOTIFY] or [Packages.YT_MUSIC]. When it is the app on the
     * music card, at the current song: its session's `sessionActivity`, else the package's launch intent.
     * [Packages.BT_AUDIO] opens the stock BT music screen and [MediaTargets.CAR_AUDIO] the car's own audio screen.
     */
    fun openApp(packageName: String)

    /**
     * Plays [item] from Up next (`skipToQueueItem`) on the session on the card. Ignored when the item is no longer in
     * that session's queue or the card shows something else; an app that ignores the command changes nothing here.
     */
    fun skipToQueueItem(item: QueueItem) {}

    // Optional capabilities: no-ops unless the active app supports them (see MediaState.shuffle/repeat/liked).
    fun toggleShuffle() {}

    fun cycleRepeat() {}

    fun toggleLike() {}
}

enum class VisualizerMode {
    /** Real FFT levels from the global output mix. */
    REAL,

    /** Tempo-less animation driven by playback state (Visualizer unavailable or returning silence). */
    SYNTHETIC,
    OFF,
}

/**
 * Audio levels for the bar visualiser. Must cost nothing while stopped: release the Visualizer when
 * stopped, when the screen is off and in standby.
 */
interface VisualizerSource {
    /** [BANDS] levels in 0..1, low to high frequency. A fresh array per frame; never mutate it. */
    val levels: StateFlow<FloatArray>
    val mode: StateFlow<VisualizerMode>

    /** Idempotent. The UI calls start() while a visualiser is on screen and stop() when none is. */
    fun start()

    fun stop()

    companion object {
        const val BANDS = 64
    }
}

enum class HandoffReason {
    BOOT,
    NETWORK_UP,
    IPHONE_USB,
    IPHONE_BLUETOOTH,
    MANUAL,

    /** ACC on without a cold boot (`com.unibroad.mcu.wakeUp`, or standby ending). */
    CAR_WAKE,

    /** The screen turned on (ACTION_SCREEN_ON). */
    SCREEN_ON,
}

/** A Spotify Connect device on the signed-in account, for the "this car" picker in the Spotify account page. */
@Immutable
data class ConnectDevice(
    val id: String,
    val name: String,
    /** Spotify's device type: "Smartphone", "Computer", "Speaker", "Automobile", ... */
    val type: String,
    val isActive: Boolean,
    /** Matches this head unit (pinned, remembered or by name). */
    val isThisUnit: Boolean,
    /** The owner pinned this device as the car. */
    val isPinned: Boolean,
)

/**
 * A Spotify account CLA Home is signed in to. Several can be: the phone connected over Bluetooth picks the one in use
 * ([isActive]): the one [phones] lists, else the first account (owner request 2026-11-24).
 */
@Immutable
data class SpotifyAccount(
    val id: String,
    /** Spotify's display name (the user id when there is none). */
    val name: String,
    /** Phone names (as the car's Bluetooth reports them) that use this account. */
    val phones: List<String>,
    val isActive: Boolean,
)

sealed interface HandoffStatus {
    data object Idle : HandoffStatus

    /** No client id was configured at build time. */
    data object NotConfigured : HandoffStatus

    data object SignedOut : HandoffStatus

    data class InProgress(val reason: HandoffReason) : HandoffStatus

    data class Transferred(val deviceName: String, val atMs: Long) : HandoffStatus

    /** Nothing to do (not playing elsewhere, or already playing here). */
    data class Skipped(val why: String, val atMs: Long) : HandoffStatus

    /** HTTP 429: retry after [untilMs]. */
    data class BackingOff(val untilMs: Long) : HandoffStatus

    /** Gave up quietly (401/404/network). [why] never contains tokens. */
    data class Failed(val why: String, val atMs: Long) : HandoffStatus
}

/** Moves Spotify playback from the phone to this unit (Spotify Web API, Authorization Code + PKCE). */
interface SpotifyHandoff {
    val status: StateFlow<HandoffStatus>
    val isSignedIn: StateFlow<Boolean>

    /** False when BuildConfig.SPOTIFY_CLIENT_ID is empty; sign-in is then unavailable. */
    val isConfigured: Boolean

    /** Safe to call repeatedly; implementations de-duplicate and back off. */
    fun trigger(reason: HandoffReason)

    /** Intent for the sign-in screen (SpotifyAuthActivity). A sign-in as another account adds that account. */
    fun signInIntent(context: Context): Intent

    /** Signs out of the account in use (the others stay). */
    fun signOut()

    /** Every signed-in account, the first being the default for phones linked to none. */
    val accounts: StateFlow<List<SpotifyAccount>> get() = NO_ACCOUNTS

    /** Links [phone] (the connected one) to account [accountId]: that phone uses it from now on, starting now. */
    fun linkPhone(accountId: String, phone: String) {}

    /**
     * The account's Spotify Connect devices right now, for the "this car" picker. Empty when signed out,
     * offline or rate limited. Safe to call from the main thread (the work runs on IO).
     */
    suspend fun connectDevices(): List<ConnectDevice> = emptyList()

    /** Pins this unit's Connect device ([ConnectDevice.id]); null goes back to automatic matching. */
    fun pinDevice(deviceId: String?) {}
}

private val NO_ACCOUNTS: StateFlow<List<SpotifyAccount>> = MutableStateFlow(emptyList())
