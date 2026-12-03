package app.clahome.media

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import android.view.KeyEvent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.clahome.core.AppServices
import app.clahome.core.HandoffStatus
import app.clahome.core.MediaColors
import app.clahome.core.MediaRepository
import app.clahome.core.MediaState
import app.clahome.core.MediaTargets
import app.clahome.core.Packages
import app.clahome.core.QueueItem
import app.clahome.media.bt.BtAudioSource
import app.clahome.media.bt.BtAudioState
import app.clahome.media.bt.StockBtTransport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Now playing (REQUIREMENTS D1, D5, B10):
 * - Android media sessions from `MediaSessionManager.getActiveSessions` (MEDIA_CONTENT_CONTROL, privileged; if
 *   that is ever refused, the same call through our enabled notification listener). [SessionPicker] chooses.
 *   Spotify and YT Music on the unit show up here.
 * - Bluetooth audio from the phone (e.g. YT Music on the iPhone), which plays through the stock BT module and has
 *   no Android session: [BtAudioSource] reads it from the stock launcher's log.
 * [SourceArbiter] picks between the two; transport goes to whichever is shown.
 *
 * Session callbacks run on the main looper and stay cheap; art decoding and Palette run on background
 * dispatchers with bounded sizes (J4); transport commands run on a serial background dispatcher.
 *
 * Up next (D6) is the session queue after the current item ([UpNext]); a tap plays it with `skipToQueueItem`
 * ([MediaCommands.skipTo]), re-checked against the live queue so a renumbered queue never plays the wrong song.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MediaSessionRepository(private val graph: AppServices) : MediaRepository {

    private val context: Context = graph.env.context
    private val scope = graph.env.scope
    private val commands: CoroutineDispatcher = graph.env.dispatchers.io.limitedParallelism(1)
    private val main = Handler(Looper.getMainLooper())
    private val bt = BtAudioSource(graph)

    /** The picked Android session as a [MediaState], or null. */
    private val session = MutableStateFlow<SessionNow?>(null)

    private class SessionNow(val media: MediaState, val active: Boolean, val lastPlayingAtMs: Long?)

    private val notice = HandoffNotice()

    /** Where transport commands go: the source on the card. Written by the state combiner. */
    @Volatile
    private var target = MediaSourceKind.NONE

    override val state: StateFlow<MediaState?> by lazy {
        combine(session, bt.state, graph.spotify.status) { s, b, handoff -> compose(s, b, handoff) }
            .stateIn(scope, SharingStarted.Eagerly, null)
    }

    // Main thread only.
    private val callbacks = HashMap<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private val queues = HashMap<MediaSession.Token, List<MediaSession.QueueItem>>()

    /** The active queue id we last re-read a session's queue for (see [cachedQueue]). */
    private val queueReadFor = HashMap<MediaSession.Token, Long>()

    /** Last Up next summary logged (counts only), so the log line appears on changes, not on every callback. */
    private var loggedUpNext: String? = null
    private val lastPlayingAt = HashMap<MediaSession.Token, Long>()
    private val activeTokens = HashSet<MediaSession.Token>()
    private val labels = HashMap<String, String>()
    private val queueArt = LruCache<String, ImageBitmap>(QUEUE_ART_CACHE)
    private var order: List<MediaSession.Token> = emptyList() // most recent first, as MediaSessionManager returns them
    private var selected: MediaController? = null

    @Volatile
    private var transport: MediaController? = null

    // Art for the selected track (main thread only).
    private var artTrack: String? = null
    private var artImage: ImageBitmap? = null
    private var artLoaded = false
    private var artJob: Job? = null
    private var colors: MediaColors = MediaColors.Neutral

    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        startCombiner()
        main.post(::register)
        bt.start()
        logCarAudioSource()
    }

    /**
     * One fixed-string line whenever the car's audio source or "playing on the unit" changes, so a car test can see
     * why the music card asks for AUX (the unit is only heard on AUX).
     */
    private fun logCarAudioSource() {
        scope.launch {
            combine(
                graph.carData.state.map { it.audioSource }.distinctUntilChanged(),
                state.map { it?.isPlaying == true }.distinctUntilChanged(),
            ) { source, playing -> source to playing }
                .collect { (source, playing) -> Log.i(TAG, "Car audio source ${source?.name ?: "unknown"}, unit playing $playing") }
        }
    }

    /** Creates [state] (and its eager combiner), so transport routing works before any screen collects it. */
    private fun startCombiner(): StateFlow<MediaState?> = state

    private fun register() {
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
        val listener = MediaSessionManager.OnActiveSessionsChangedListener { controllers -> onSessions(controllers.orEmpty()) }
        for (component in listOf(null, ComponentName(context, NOTIFICATION_LISTENER))) {
            try {
                msm.addOnActiveSessionsChangedListener(listener, component, main)
                onSessions(msm.getActiveSessions(component))
                if (component != null) Log.i(TAG, "Media sessions via the notification listener")
                return
            } catch (e: SecurityException) {
                // null needs MEDIA_CONTENT_CONTROL; the listener component needs notification access.
            }
        }
        Log.w(TAG, "No access to media sessions (MEDIA_CONTENT_CONTROL / notification access); Bluetooth audio only")
    }

    private fun onSessions(controllers: List<MediaController>) {
        val active = controllers.filter { it.packageName != Packages.SELF }
        val tokens = active.map { it.sessionToken }.toSet()
        callbacks.keys.filter { it !in tokens }.forEach { token ->
            callbacks.remove(token)?.let { (c, cb) -> runCatching { c.unregisterCallback(cb) } }
            queues.remove(token)
            queueReadFor.remove(token)
            lastPlayingAt.remove(token)
            activeTokens.remove(token)
        }
        active.forEach { c ->
            val token = c.sessionToken
            if (token !in callbacks) {
                val cb = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) = reselect()
                    override fun onMetadataChanged(metadata: MediaMetadata?) = reselect()
                    override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) {
                        queues[token] = queue?.toList().orEmpty()
                        queueReadFor.remove(token)
                        reselect()
                    }
                    override fun onSessionDestroyed() = reselect()
                }
                c.registerCallback(cb, main)
                callbacks[token] = c to cb
                queues[token] = readQueue(c)
            }
        }
        order = active.map { it.sessionToken }
        reselect()
    }

    private fun reselect() {
        val controllers = order.mapNotNull { callbacks[it]?.first }
        val snapshots = controllers.map { SessionSnapshot(it.sessionToken, it.playbackState?.state, it.trackTitle() != null) }
        val key = SessionPicker.pick(snapshots, selected?.sessionToken)
        val pick = controllers.firstOrNull { it.sessionToken == key }
        selected = pick
        transport = pick
        publish(pick)
    }

    private fun MediaController.trackTitle(): String? {
        val md = metadata ?: return null
        return (md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))
            ?.takeIf { it.isNotBlank() }
    }

    private fun publish(c: MediaController?) {
        val md = c?.metadata
        val title = c?.trackTitle()
        if (c == null || md == null || title == null) {
            session.value = null
            return
        }
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        val album = md.getString(MediaMetadata.METADATA_KEY_ALBUM)
        val ps = c.playbackState
        val active = SessionPicker.isActive(ps?.state)
        val playing = ps?.state == PlaybackState.STATE_PLAYING
        val now = graph.env.clock.nowMs()
        // Stamped while playing and once more when it stops: "played most recently" compares end times.
        val token = c.sessionToken
        if (active) activeTokens.add(token)
        if (active || activeTokens.remove(token)) lastPlayingAt[token] = now
        val trackKey = "${c.packageName}|$title|$artist|$album"
        ensureArt(trackKey, md)

        val custom = ps?.customActions.orEmpty().map { it.action.lowercase() }
        val queue = cachedQueue(c, ps)
        val current = CurrentTrack(title, artist, md.getString(MediaMetadata.METADATA_KEY_MEDIA_ID))
        session.value = SessionNow(
            media = MediaState(
                appPackage = c.packageName,
                appLabel = labelOf(c.packageName),
                title = title,
                artist = artist,
                album = album,
                art = artImage,
                durationMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0L),
                positionMs = ps?.position?.coerceAtLeast(0L) ?: 0L,
                // PlaybackState uses elapsedRealtime, the same base as our Clock.
                positionUpdatedAtMs = ps?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
                // Buffering/skipping counts as playing for the controls; the position only runs while really playing.
                isPlaying = active,
                playbackSpeed = if (playing) ps?.playbackSpeed?.takeIf { it > 0f } ?: 1f else 0f,
                colors = colors,
                queue = upNext(queue, ps, current),
                queueShared = queue.isNotEmpty(),
                shuffle = if (custom.any { "shuffle" in it }) false else null,
                repeat = null,
                liked = likedFrom(custom),
            ),
            active = active,
            lastPlayingAtMs = lastPlayingAt[c.sessionToken],
        )
    }

    /** Combines the session and Bluetooth audio into what the card shows, plus the "Continued from iPhone" window. */
    private fun compose(s: SessionNow?, b: BtAudioState, handoff: HandoffStatus): MediaState? {
        val kind = SourceArbiter.choose(
            sessionHasTrack = s != null,
            sessionPlaying = s?.active == true,
            sessionLastPlayingAtMs = s?.lastPlayingAtMs,
            btHasTrack = b.connected && b.hasTrack,
            btPlaying = b.playing,
            btLastPlayingAtMs = b.lastPlayingAtMs,
        )
        target = kind
        val now = graph.env.clock.nowMs()
        val media = when (kind) {
            MediaSourceKind.SESSION -> s?.media
            MediaSourceKind.BLUETOOTH -> bluetoothState(b, now)
            MediaSourceKind.NONE -> null
        }
        if (handoff is HandoffStatus.Transferred) notice.onTransferred(handoff.atMs)
        val until = notice.untilMs(media, now)
        return if (media != null && until > 0) media.copy(handoffNoticeUntilMs = until) else media
    }

    /** The phone's Bluetooth audio as a card: track and artist, no art, no position (the module doesn't report it). */
    private fun bluetoothState(b: BtAudioState, now: Long) = MediaState(
        appPackage = Packages.BT_AUDIO,
        appLabel = BT_LABEL,
        title = b.title.orEmpty(),
        artist = b.artist,
        album = null,
        art = null,
        durationMs = 0L,
        positionMs = 0L,
        positionUpdatedAtMs = now,
        isPlaying = b.playing,
        playbackSpeed = 0f,
        colors = MediaColors.Neutral,
    )

    // Art: decoded once per track, bounded to MAX_ART_PX, Palette off the main thread. The previous colours stay
    // until the new art is ready, so the 1.5 s colour crossfade goes old → new without a grey dip.
    private fun ensureArt(trackKey: String, md: MediaMetadata) {
        val newTrack = trackKey != artTrack
        if (newTrack) {
            artTrack = trackKey
            artImage = null
            artLoaded = false
            artJob?.cancel()
        } else if (artLoaded || artJob?.isActive == true) {
            return
        }
        val bitmap = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val uri = listOf(
            MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
            MediaMetadata.METADATA_KEY_ART_URI,
            MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI,
        ).firstNotNullOfOrNull { k -> md.getString(k)?.let(Uri::parse)?.takeIf { it.scheme in LOCAL_ART_SCHEMES } }
        if (bitmap == null && uri == null) {
            // No art (yet). Some apps send the art in a second metadata update: that one loads it.
            if (newTrack) colors = MediaColors.Neutral
            return
        }
        artJob = scope.launch(graph.env.dispatchers.default) {
            val loaded = try {
                val source = if (bitmap != null) softwareCopy(bitmap) else uri?.let { withContext(graph.env.dispatchers.io) { decodeUri(it) } }
                source?.scaledToFit(MAX_ART_PX)?.let { scaled -> scaled.asImageBitmap().also { it.prepareToDraw() } to ArtColors.fromBitmap(scaled) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "Album art unusable: ${e.javaClass.simpleName}")
                null
            }
            withContext(graph.env.dispatchers.main) {
                if (artTrack != trackKey) return@withContext
                artLoaded = true
                artImage = loaded?.first
                colors = loaded?.second ?: MediaColors.Neutral
                publish(selected)
            }
        }
    }

    /** Palette and scaling need pixel access, which hardware bitmaps don't allow. */
    private fun softwareCopy(b: Bitmap): Bitmap? =
        if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b

    /** Local art only (content:// or android.resource://), decoded straight to <= [MAX_ART_PX] in software memory. */
    private fun decodeUri(uri: Uri): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            var sample = 1
            while (longest / (sample * 2) >= MAX_ART_PX) sample *= 2
            decoder.setTargetSampleSize(sample)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (e: java.io.IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    /** The session's queue; `null`-safe and never throws (a dead session reads as no queue). */
    private fun readQueue(c: MediaController): List<MediaSession.QueueItem> =
        runCatching { c.queue?.toList() }.getOrNull().orEmpty()

    /**
     * The cached queue, re-read once per active item when that item isn't in it: some apps change the active id before
     * (or without) a fresh onQueueChanged, which left Up next on a stale list.
     */
    private fun cachedQueue(c: MediaController, ps: PlaybackState?): List<MediaSession.QueueItem> {
        val token = c.sessionToken
        val cached = queues[token].orEmpty()
        val activeId = ps?.activeQueueItemId ?: MediaSession.QueueItem.UNKNOWN_ID.toLong()
        if (activeId == MediaSession.QueueItem.UNKNOWN_ID.toLong() || cached.any { it.queueId == activeId }) return cached
        if (queueReadFor[token] == activeId) return cached
        queueReadFor[token] = activeId
        return readQueue(c).also { queues[token] = it }
    }

    /** Up to [MAX_QUEUE] items after the playing one ([UpNext]); art scaled once and cached. */
    private fun upNext(queue: List<MediaSession.QueueItem>, ps: PlaybackState?, current: CurrentTrack): List<QueueItem> {
        if (queue.isEmpty()) {
            logUpNext("Up next: the app shares no queue")
            return emptyList()
        }
        val entries = queue.map { item ->
            val d = item.description
            SessionQueueEntry(item.queueId, d.title?.toString(), d.subtitle?.toString(), d.mediaId)
        }
        val activeId = ps?.activeQueueItemId ?: QueueItem.NO_ID
        val at = UpNext.currentIndex(entries, activeId, current)
        val next = UpNext.after(entries, activeId, current, MAX_QUEUE)
        logUpNext("Up next: ${next.size} shown of ${entries.size} queued, current item ${if (at >= 0) "at $at" else "not in the queue"}")
        val byId = queue.associateBy { it.queueId }
        return next.map { e ->
            val title = e.title.orEmpty()
            val artKey = "${e.id}|$title"
            val art = queueArt.get(artKey) ?: byId[e.id]?.description?.iconBitmap?.let(::softwareCopy)?.scaledToFit(QUEUE_ART_PX)?.asImageBitmap()
                ?.also { queueArt.put(artKey, it) }
            QueueItem(title = title, artist = e.subtitle, art = art, id = e.id)
        }
    }

    /** Counts and positions only: never titles (release logs carry no PII). */
    private fun logUpNext(summary: String) {
        if (summary == loggedUpNext) return
        loggedUpNext = summary
        Log.i(TAG, summary)
    }

    private fun labelOf(pkg: String): String = labels.getOrPut(pkg) {
        when (pkg) {
            Packages.SPOTIFY -> "Spotify"
            Packages.YT_MUSIC -> "YouTube Music"
            else -> try {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) {
                pkg
            }
        }
    }

    /** A "remove from library" action means the track is liked; an "add/save/like" one means it isn't. */
    private fun likedFrom(actions: List<String>): Boolean? {
        val like = actions.filter { it.isLikeAction() }
        if (like.isEmpty()) return null
        return like.any { "remove" in it || "unlike" in it || "unsave" in it }
    }

    // Commands: fire-and-forget on a serial background dispatcher, to whichever source is on the card.

    override fun next() = when (target) {
        MediaSourceKind.BLUETOOTH -> bluetooth { StockBtTransport.next(context) }
        else -> command(KeyEvent.KEYCODE_MEDIA_NEXT) { skipToNext() }
    }

    override fun previous() = when (target) {
        MediaSourceKind.BLUETOOTH -> bluetooth { StockBtTransport.previous(context) }
        else -> command(KeyEvent.KEYCODE_MEDIA_PREVIOUS) { skipToPrevious() }
    }

    override fun playPause() {
        val playing = state.value?.isPlaying == true
        when (target) {
            MediaSourceKind.BLUETOOTH -> bluetooth { StockBtTransport.playPause(context, playing) }
            else -> command(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) { if (playing) pause() else play() }
        }
    }

    override fun seekTo(positionMs: Long) {
        if (target == MediaSourceKind.SESSION) command(null) { seekTo(positionMs.coerceAtLeast(0L)) }
    }

    override fun toggleShuffle() = customAction { "shuffle" in it }

    override fun cycleRepeat() = customAction { "repeat" in it }

    override fun toggleLike() = customAction { it.isLikeAction() }

    override fun skipToQueueItem(item: QueueItem) {
        if (target != MediaSourceKind.SESSION || !item.playable) return
        scope.launch(commands) {
            val result = MediaCommands.skipTo(transport?.let(::ControllerControls), item)
            Log.i(TAG, "Up next tap: ${result.name.lowercase()}")
        }
    }

    override fun openApp(packageName: String) {
        when (packageName) {
            Packages.BT_AUDIO -> return graph.stockLauncher.openBtMusic()
            MediaTargets.CAR_AUDIO -> return graph.stockLauncher.openOriginalScreen()
        }
        // The card's session, when it is this app: its sessionActivity opens the app at the current song.
        val session = transport?.takeIf { target == MediaSourceKind.SESSION && it.packageName == packageName }?.let(::ControllerControls)
        if (!MediaCommands.openApp(packageName, session, ::launch)) Log.w(TAG, "No activity for the media app")
    }

    /** The package's launch intent, as a new task. */
    private fun launch(packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    /** [SessionControls] over a real controller. Binder failures read as "nothing" rather than throwing. */
    private inner class ControllerControls(private val c: MediaController) : SessionControls {
        override val packageName: String get() = c.packageName

        override fun queue(): List<SessionQueueEntry> = readQueue(c).map {
            SessionQueueEntry(it.queueId, it.description.title?.toString(), it.description.subtitle?.toString(), it.description.mediaId)
        }

        override fun activeQueueItemId(): Long =
            runCatching { c.playbackState?.activeQueueItemId }.getOrNull() ?: QueueItem.NO_ID

        override fun currentTrack(): CurrentTrack? = runCatching {
            val md = c.metadata ?: return@runCatching null
            CurrentTrack(c.trackTitle(), md.getString(MediaMetadata.METADATA_KEY_ARTIST), md.getString(MediaMetadata.METADATA_KEY_MEDIA_ID))
        }.getOrNull()

        override fun skipToQueueItem(id: Long): Boolean = runCatching { c.transportControls.skipToQueueItem(id) }
            .onFailure { Log.w(TAG, "Skip to queue item failed: ${it.javaClass.simpleName}") }
            .isSuccess

        override fun openSessionActivity(): Boolean {
            val activity = runCatching { c.sessionActivity }.getOrNull() ?: return false
            return try {
                activity.send()
                true
            } catch (e: PendingIntent.CanceledException) {
                Log.w(TAG, "The media app's session activity was cancelled; opening the app instead")
                false
            }
        }
    }

    private fun bluetooth(block: () -> Unit) {
        scope.launch(commands) { block() }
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
        if (target != MediaSourceKind.SESSION) return
        scope.launch(commands) {
            val c = transport ?: return@launch
            val action = c.playbackState?.customActions?.firstOrNull { match(it.action.lowercase()) } ?: return@launch
            runCatching { c.transportControls.sendCustomAction(action, null) }
        }
    }

    /** No session to talk to: the system routes the key to the last media-button receiver (e.g. a paused app). */
    private fun dispatchMediaKey(code: Int) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val now = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    private fun String.isLikeAction() = "like" in this || "heart" in this || "favorite" in this || "library" in this ||
        "collection" in this || "thumb" in this

    private companion object {
        const val TAG = "MediaRepository"
        const val BT_LABEL = "Bluetooth"
        const val NOTIFICATION_LISTENER = "app.clahome.system.WazeNotificationListener"

        /** Home art is 496×200 (crop) and the Media page 300×300: 512 px keeps both sharp at ≤ 1 MB. */
        const val MAX_ART_PX = 512
        const val QUEUE_ART_PX = 96
        const val QUEUE_ART_CACHE = 16
        const val MAX_QUEUE = 4
        val LOCAL_ART_SCHEMES = setOf(ContentResolver.SCHEME_CONTENT, ContentResolver.SCHEME_ANDROID_RESOURCE)
    }
}

/** Scales down (never up) so the longest side is at most [maxPx]. */
internal fun Bitmap.scaledToFit(maxPx: Int): Bitmap {
    val longest = maxOf(width, height)
    if (longest <= maxPx) return this
    val f = maxPx.toFloat() / longest
    return Bitmap.createScaledBitmap(this, (width * f).toInt().coerceAtLeast(1), (height * f).toInt().coerceAtLeast(1), true)
}
