package app.clahome.media

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.clahome.core.AppServices
import app.clahome.core.HandoffStatus
import app.clahome.core.MediaColors
import app.clahome.core.MediaRepository
import app.clahome.core.MediaState
import app.clahome.core.Packages
import app.clahome.core.QueueItem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Now playing from `MediaSessionManager.getActiveSessions` (MEDIA_CONTENT_CONTROL, privileged). The session
 * in the playing state wins, else the most recent one. Session callbacks run on the main looper (cheap);
 * art scaling and Palette run on the default dispatcher; transport commands on a serial background
 * dispatcher, so nothing blocks the UI.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MediaSessionRepository(private val graph: AppServices) : MediaRepository {

    private val context: Context = graph.env.context
    private val scope = graph.env.scope
    private val commands: CoroutineDispatcher = graph.env.dispatchers.io.limitedParallelism(1)
    private val main = Handler(Looper.getMainLooper())

    private val raw = MutableStateFlow<MediaState?>(null)

    override val state: StateFlow<MediaState?> by lazy {
        combine(raw, graph.spotify.status) { media, handoff ->
            val until = (handoff as? HandoffStatus.Transferred)?.atMs?.plus(HANDOFF_NOTICE_MS) ?: 0L
            if (media != null && media.appPackage == Packages.SPOTIFY && until > 0) media.copy(handoffNoticeUntilMs = until)
            else media
        }.stateIn(scope, SharingStarted.Eagerly, null)
    }

    // Main thread only.
    private val callbacks = HashMap<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private var selected: MediaController? = null

    @Volatile
    private var transport: MediaController? = null

    private var artJob: Job? = null
    private var artKey: String? = null
    private var artCache: Pair<ImageBitmap?, MediaColors> = null to MediaColors.Neutral

    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        main.post(::register)
    }

    private fun register() {
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
        try {
            msm.addOnActiveSessionsChangedListener({ controllers -> onSessions(controllers.orEmpty()) }, null, main)
            onSessions(msm.getActiveSessions(null))
        } catch (e: SecurityException) {
            Log.w(TAG, "MEDIA_CONTENT_CONTROL not granted; now playing is unavailable")
        }
    }

    private fun onSessions(controllers: List<MediaController>) {
        val active = controllers.filter { it.packageName != Packages.SELF }
        val tokens = active.map { it.sessionToken }.toSet()
        callbacks.keys.filter { it !in tokens }.forEach { token ->
            callbacks.remove(token)?.let { (c, cb) -> c.unregisterCallback(cb) }
        }
        active.forEach { c ->
            if (c.sessionToken !in callbacks) {
                val cb = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) = reselect()
                    override fun onMetadataChanged(metadata: MediaMetadata?) = reselect()
                    override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) = reselect()
                    override fun onSessionDestroyed() = reselect()
                }
                c.registerCallback(cb, main)
                callbacks[c.sessionToken] = c to cb
            }
        }
        order = active.map { it.sessionToken }
        reselect()
    }

    // Most recent first, as MediaSessionManager returns them.
    private var order: List<MediaSession.Token> = emptyList()

    private fun reselect() {
        val controllers = order.mapNotNull { callbacks[it]?.first }
        val pick = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: controllers.firstOrNull { it.metadata != null }
        selected = pick
        transport = pick
        publish(pick)
    }

    private fun publish(c: MediaController?) {
        val md = c?.metadata
        if (c == null || md == null) {
            raw.value = null
            return
        }
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        if (title.isNullOrBlank()) {
            raw.value = null
            return
        }
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        val album = md.getString(MediaMetadata.METADATA_KEY_ALBUM)
        val ps = c.playbackState
        val key = "${c.packageName}|$title|$artist|$album"
        if (key != artKey) loadArt(key, md)

        val custom = ps?.customActions.orEmpty().map { it.action.lowercase() }
        raw.value = MediaState(
            appPackage = c.packageName,
            appLabel = labelOf(c.packageName),
            title = title,
            artist = artist,
            album = album,
            art = artCache.first.takeIf { key == artKey },
            durationMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0L),
            positionMs = ps?.position?.coerceAtLeast(0L) ?: 0L,
            // PlaybackState uses elapsedRealtime, the same base as our Clock.
            positionUpdatedAtMs = ps?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
            isPlaying = ps?.state == PlaybackState.STATE_PLAYING,
            playbackSpeed = ps?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            colors = if (key == artKey) artCache.second else MediaColors.Neutral,
            queue = queueOf(c, ps),
            shuffle = if (custom.any { "shuffle" in it }) false else null,
            repeat = null,
            liked = if (custom.any { it.isLikeAction() }) false else null,
        )
    }

    private fun loadArt(key: String, md: MediaMetadata) {
        artKey = key
        artCache = null to MediaColors.Neutral
        artJob?.cancel()
        val bitmap = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            ?: return
        artJob = scope.launch(graph.env.dispatchers.default) {
            val scaled = bitmap.scaledToFit(MAX_ART_PX)
            val colors = ArtColors.fromBitmap(scaled)
            val image = scaled.asImageBitmap().also { it.prepareToDraw() }
            withContext(graph.env.dispatchers.main) {
                if (artKey == key) {
                    artCache = image to colors
                    publish(selected)
                }
            }
        }
    }

    private fun queueOf(c: MediaController, ps: PlaybackState?): List<QueueItem> {
        val queue = c.queue ?: return emptyList()
        val activeId = ps?.activeQueueItemId ?: MediaSession.QueueItem.UNKNOWN_ID.toLong()
        val start = queue.indexOfFirst { it.queueId == activeId }.let { if (it < 0) 0 else it + 1 }
        return queue.drop(start).take(MAX_QUEUE).mapNotNull { item ->
            val d = item.description
            val title = d.title?.toString() ?: return@mapNotNull null
            QueueItem(title = title, artist = d.subtitle?.toString(), art = d.iconBitmap?.scaledToFit(QUEUE_ART_PX)?.asImageBitmap())
        }
    }

    private fun labelOf(pkg: String): String = when (pkg) {
        Packages.SPOTIFY -> "Spotify"
        Packages.YT_MUSIC -> "YouTube Music"
        else -> try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) {
            pkg
        }
    }

    // Commands: fire-and-forget on a serial background dispatcher.

    override fun next() = command(KeyEvent.KEYCODE_MEDIA_NEXT) { skipToNext() }

    override fun previous() = command(KeyEvent.KEYCODE_MEDIA_PREVIOUS) { skipToPrevious() }

    override fun playPause() {
        val playing = transport?.playbackState?.state == PlaybackState.STATE_PLAYING
        command(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) { if (playing) pause() else play() }
    }

    override fun seekTo(positionMs: Long) = command(null) { seekTo(positionMs.coerceAtLeast(0L)) }

    override fun toggleShuffle() = customAction { "shuffle" in it }

    override fun cycleRepeat() = customAction { "repeat" in it }

    override fun toggleLike() = customAction { it.isLikeAction() }

    override fun openApp(packageName: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }

    private fun command(fallbackKey: Int?, action: MediaController.TransportControls.() -> Unit) {
        scope.launch(commands) {
            val c = transport
            when {
                c != null -> runCatching { c.transportControls.action() }
                    .onFailure { Log.w(TAG, "Transport command failed: ${it.javaClass.simpleName}") }
                fallbackKey != null -> dispatchMediaKey(fallbackKey)
            }
        }
    }

    private fun customAction(match: (String) -> Boolean) {
        scope.launch(commands) {
            val c = transport ?: return@launch
            val action = c.playbackState?.customActions?.firstOrNull { match(it.action.lowercase()) } ?: return@launch
            runCatching { c.transportControls.sendCustomAction(action, null) }
        }
    }

    /** No session to talk to: the last media-button receiver (e.g. a paused app) gets a key. */
    private fun dispatchMediaKey(code: Int) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val now = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    private fun String.isLikeAction() = "like" in this || "heart" in this || "favorite" in this || "library" in this || "thumb" in this

    private companion object {
        const val TAG = "MediaRepository"
        const val HANDOFF_NOTICE_MS = 4_000L
        const val MAX_ART_PX = 600
        const val QUEUE_ART_PX = 96
        const val MAX_QUEUE = 4
    }
}

/** Scales down (never up) so the longest side is at most [maxPx]. */
internal fun Bitmap.scaledToFit(maxPx: Int): Bitmap {
    val longest = maxOf(width, height)
    if (longest <= maxPx) return this
    val f = maxPx.toFloat() / longest
    return Bitmap.createScaledBitmap(this, (width * f).toInt().coerceAtLeast(1), (height * f).toInt().coerceAtLeast(1), true)
}
