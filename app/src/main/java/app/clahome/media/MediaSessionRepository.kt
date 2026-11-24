package app.clahome.media

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ComponentName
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
import androidx.compose.ui.graphics.asAndroidBitmap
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
 *
 * Art ([ArtUris]): a shared bitmap first, then a local URI (decoded here, bounded, in software memory), then an
 * HTTPS URL on an allowlisted image CDN, loaded through the music card's cover cache ([MediaModule.covers]). The kind
 * of art each app sends is logged once per app, kind and place (scheme and host only).
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MediaSessionRepository(private val graph: AppServices) : MediaRepository {

    private val context: Context = graph.env.context
    private val scope = graph.env.scope
    private val commands: CoroutineDispatcher = graph.env.dispatchers.io.limitedParallelism(1)
    /** Up next art from local URIs: two decodes at a time at most (the MT6771 is slow). */
    private val queueDecodes: CoroutineDispatcher = graph.env.dispatchers.io.limitedParallelism(2)
    private val covers by lazy { MediaModule.covers(graph) }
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
        combine(session, bt.state, graph.spotify.status, btArt) { s, b, handoff, _ -> compose(s, b, handoff) }
            .stateIn(scope, SharingStarted.Eagerly, null)
    }

    /** The phone's Bluetooth song's cover, looked up on Spotify ([MusicPicks.artFor]), by "title|artist". */
    private class BtArt(val key: String, val art: ImageBitmap, val colors: MediaColors)

    private val btArt = MutableStateFlow<BtArt?>(null)

    @Volatile
    private var btArtAsked: String? = null

    /** The Bluetooth card with its cover once found; asks for it once per song (the module sends title and artist only). */
    private fun withBtArt(media: MediaState, b: BtAudioState): MediaState {
        val title = b.title?.trim()?.takeIf { it.isNotEmpty() } ?: return media
        val key = title.lowercase() + "|" + b.artist?.trim()?.lowercase().orEmpty()
        btArt.value?.takeIf { it.key == key }?.let { return media.copy(art = it.art, colors = it.colors) }
        if (btArtAsked == key) return media
        btArtAsked = key
        val picks = graph.musicPicks ?: return media
        scope.launch(graph.env.dispatchers.io) {
            val art = runCatching { picks.artFor(title, b.artist, MAX_ART_PX) }.getOrNull() ?: return@launch
            val colors = runCatching { ArtColors.fromBitmap(art.asAndroidBitmap()) }.getOrDefault(MediaColors.Neutral)
            if (btArtAsked == key) btArt.value = BtArt(key, art, colors)
        }
        return media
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
    /** Local-URI queue art being decoded, and art that failed to decode (not retried while it is remembered). */
    private val queueArtLoading = HashSet<String>()
    private val queueArtFailed = LruCache<String, Boolean>(QUEUE_ART_CACHE)
    /** "package|place|kind" already logged (main thread only; bounded by [MAX_ART_KIND_LOGS]). */
    private val loggedArtKinds = HashSet<String>()
    private var order: List<MediaSession.Token> = emptyList() // most recent first, as MediaSessionManager returns them
    private var selected: MediaController? = null

    @Volatile
    private var transport: MediaController? = null

    // Art for the selected track (main thread only).
    private var artTrack: String? = null
    private var artImage: ImageBitmap? = null
    private var artLoaded = false
    /** How good the art loaded or loading for [artTrack] is: better art in a later metadata update replaces it. */
    private var artRank = ArtUris.Rank.NONE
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
        ensureArt(trackKey, c.packageName, md)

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
                queue = upNext(c.packageName, queue, ps, current),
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
            bt = b,
        )
        target = kind
        val now = graph.env.clock.nowMs()
        val media = when (kind) {
            MediaSourceKind.SESSION -> s?.media
            MediaSourceKind.BLUETOOTH -> withBtArt(bluetoothMedia(b, now), b)
            MediaSourceKind.NONE -> null
        }
        if (handoff is HandoffStatus.Transferred) notice.onTransferred(handoff.atMs)
        val until = notice.untilMs(media, now)
        return if (media != null && until > 0) media.copy(handoffNoticeUntilMs = until) else media
    }

    // Art: decoded once per track, bounded to MAX_ART_PX, Palette off the main thread. The previous colours stay
    // until the new art is ready, so the 1.5 s colour crossfade goes old → new without a grey dip. A later metadata
    // update with better art (a bitmap after CDN art) replaces it; the same or worse art isn't loaded again.
    private fun ensureArt(trackKey: String, pkg: String, md: MediaMetadata) {
        val bitmap = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val uris = ART_URI_KEYS.map { md.getString(it) }
        val offer = ArtUris.track(bitmap != null, uris)
        logArtKind(pkg, "current track", ArtUris.kind(bitmap != null, uris.firstOrNull { !it.isNullOrBlank() }))
        val newTrack = trackKey != artTrack
        if (newTrack) {
            artTrack = trackKey
            artImage = null
            artLoaded = false
            artRank = ArtUris.Rank.NONE
            artJob?.cancel()
        } else if (!ArtUris.replaces(offer.rank, artRank, artLoaded || artJob?.isActive == true)) {
            return
        }
        if (offer == ArtUris.TrackArt.None) {
            // No art (yet). Some apps send the art in a second metadata update: that one loads it.
            if (newTrack) colors = MediaColors.Neutral
            return
        }
        artJob?.cancel()
        artRank = offer.rank
        artLoaded = false
        artJob = scope.launch(graph.env.dispatchers.default) {
            val loaded = try {
                val source = when (offer) {
                    ArtUris.TrackArt.Bitmap -> bitmap?.let(::softwareCopy)
                    is ArtUris.TrackArt.Local -> withContext(graph.env.dispatchers.io) { decodeUri(Uri.parse(offer.uri), MAX_ART_PX) }
                    // Decoded by the cover cache to <= MAX_ART_PX, ARGB_8888 in software memory (Palette can read it).
                    is ArtUris.TrackArt.Remote -> covers.cover(offer.url, MAX_ART_PX)?.asAndroidBitmap()
                    ArtUris.TrackArt.None -> null
                }
                source?.scaledToFit(MAX_ART_PX)?.let { scaled -> scaled.asImageBitmap().also { it.prepareToDraw() } to ArtColors.fromBitmap(scaled) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "Album art unusable: ${e.javaClass.simpleName}")
                null
            }
            withContext(graph.env.dispatchers.main) {
                if (artTrack != trackKey) return@withContext
                artLoaded = true
                // Better art that fails keeps what is already shown (e.g. CDN art, then a broken bitmap).
                if (loaded == null && artImage != null) return@withContext
                artImage = loaded?.first
                colors = loaded?.second ?: MediaColors.Neutral
                publish(selected)
            }
        }
    }

    /** Palette and scaling need pixel access, which hardware bitmaps don't allow. */
    private fun softwareCopy(b: Bitmap): Bitmap? =
        if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b

    /** Local art only (content:// or android.resource://), decoded straight to about [maxPx] in software memory. */
    private fun decodeUri(uri: Uri, maxPx: Int): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            var sample = 1
            while (longest / (sample * 2) >= maxPx) sample *= 2
            decoder.setTargetSampleSize(sample)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (e: java.io.IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    /**
     * One line per app, place ("current track" / "up next") and kind of art ([ArtUris.kind]: bitmap, content, https
     * host, none...), so a car test shows what each app really sends. Never URLs, titles or ids.
     */
    private fun logArtKind(pkg: String, place: String, kind: String) {
        if (loggedArtKinds.size >= MAX_ART_KIND_LOGS) return
        if (loggedArtKinds.add("$pkg|$place|$kind")) Log.i(TAG, "Art from $pkg, $place: $kind")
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

    /**
     * Up to [MAX_QUEUE] items after the playing one ([UpNext]). Art: the item's bitmap (scaled once and cached), else
     * its local icon URI (decoded off the main thread, then the card updates), else its icon URI as an allowlisted CDN
     * URL ([QueueItem.artUrl], loaded by the cover cache). Cache keys carry the song (and the URI), so a renumbered
     * queue id never shows another song's art.
     */
    private fun upNext(pkg: String, queue: List<MediaSession.QueueItem>, ps: PlaybackState?, current: CurrentTrack): List<QueueItem> {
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
            val d = byId[e.id]?.description
            val icon = d?.iconBitmap
            val iconUri = d?.iconUri?.toString()
            logArtKind(pkg, "up next", ArtUris.kind(icon != null, iconUri))
            var artUrl: String? = null
            val art = when {
                icon != null -> {
                    val key = "${e.id}|$title"
                    queueArt.get(key) ?: softwareCopy(icon)?.scaledToFit(QUEUE_ART_PX)?.asImageBitmap()?.also { queueArt.put(key, it) }
                }
                iconUri != null && ArtUris.isLocal(iconUri) -> {
                    val key = "${e.id}|$title|$iconUri"
                    queueArt.get(key).also { if (it == null) decodeQueueArt(key, iconUri) }
                }
                else -> {
                    artUrl = ArtUris.remote(iconUri)
                    null
                }
            }
            QueueItem(title = title, artist = e.subtitle, art = art, id = e.id, artUrl = artUrl)
        }
    }

    /** Decodes a queue item's local icon URI off the main thread, then republishes so the card shows it. */
    private fun decodeQueueArt(key: String, uri: String) {
        if (key in queueArtLoading || queueArtFailed.get(key) != null) return
        queueArtLoading.add(key)
        scope.launch(queueDecodes) {
            val art = try {
                decodeUri(Uri.parse(uri), QUEUE_ART_PX)?.scaledToFit(QUEUE_ART_PX)?.asImageBitmap()?.also { it.prepareToDraw() }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "Up next art unusable: ${e.javaClass.simpleName}")
                null
            }
            withContext(graph.env.dispatchers.main) {
                queueArtLoading.remove(key)
                if (art == null) {
                    queueArtFailed.put(key, true)
                } else {
                    queueArt.put(key, art)
                    publish(selected)
                }
            }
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
        const val NOTIFICATION_LISTENER = "app.clahome.system.WazeNotificationListener"

        /** Home art is 496×200 (crop) and the Media page 300×300: 512 px keeps both sharp at ≤ 1 MB. */
        const val MAX_ART_PX = 512
        /** Up next covers on the Home music card are 116 px squares (docs: round 3 spec section 5). */
        const val QUEUE_ART_PX = 116
        /** Room for every Up next cover twice over (MAX_QUEUE 20): a smaller cache evicted and re-decoded them in a loop. */
        const val QUEUE_ART_CACHE = 48
        /** Up next on the music card scrolls sideways (owner 2026-11-24): a long run of it, not just a screenful. */
        const val MAX_QUEUE = 20
        /** Art kind lines per process: a handful of apps x places x kinds; the cap only guards against a runaway app. */
        const val MAX_ART_KIND_LOGS = 64
        val ART_URI_KEYS = listOf(
            MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
            MediaMetadata.METADATA_KEY_ART_URI,
            MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI,
        )
    }
}

/** Scales down (never up) so the longest side is at most [maxPx]. */
internal fun Bitmap.scaledToFit(maxPx: Int): Bitmap {
    val longest = maxOf(width, height)
    if (longest <= maxPx) return this
    val f = maxPx.toFloat() / longest
    return Bitmap.createScaledBitmap(this, (width * f).toInt().coerceAtLeast(1), (height * f).toInt().coerceAtLeast(1), true)
}
