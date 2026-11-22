package app.clahome.media.picks

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import app.clahome.core.AppServices
import app.clahome.core.Clock
import app.clahome.core.MediaRepository
import app.clahome.core.MediaState
import app.clahome.core.Packages
import app.clahome.core.QueueItem
import app.clahome.core.SpeedSource
import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.DeviceMatch
import app.clahome.media.spotify.DeviceMatcher
import app.clahome.media.spotify.OkHttpSpotifyApi
import app.clahome.media.spotify.Pkce
import app.clahome.media.spotify.PlayRequest
import app.clahome.media.spotify.PlaylistsResponse
import app.clahome.media.spotify.RecentlyPlayedResponse
import app.clahome.media.spotify.SpotifyDevice
import app.clahome.media.spotify.SpotifyHandoffImpl
import app.clahome.media.spotify.SpotifyLibraryApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** The Spotify account as the picks see it: configured at build time, signed in, and the sign-in screen. */
internal interface PicksAccount {
    val isConfigured: Boolean
    val isSignedIn: StateFlow<Boolean>

    /** Opens the existing sign-in flow (SpotifyAuthActivity, which asks for [Pkce.SCOPES]). */
    fun openSignIn()
}

/**
 * The music card's lists and actions (spec round 3, sections 5 and 6).
 *
 * - [PickTab.UP_NEXT]: the playing app's session queue (MediaRepository, [app.clahome.media.UpNext]); live, never
 *   cached. A tap is `skipToQueueItem`, re-checked against the live queue by the repository.
 * - [PickTab.RECENT] / [PickTab.PLAYLISTS]: the Web API ([PicksMapping]). The last good copy is kept in memory and in
 *   [store]; after a restart it shows at once as `Ready(stale = true)`. A list refreshes when its chip opens
 *   ([refresh]), when the track changes and when Home comes back into view, each list at most once a minute
 *   ([RefreshGate]; playlists at most every [PLAYLISTS_BACKGROUND_INTERVAL_MS] from track changes). Offline or a
 *   server error keeps the cached copy (marked stale) without any error text.
 * - A missing account or a token without the list's scope shows [PickList.NeedsSignIn]; [signIn] opens the existing
 *   flow. The scope check is local (no network), so a list leaves NeedsSignIn as soon as Home is back after a
 *   successful sign-in. Signing out wipes the cached lists.
 * - [play] for a track or playlist goes through [PlayOnCar]: the Web API on the unit's device, else Spotify's media
 *   session on the unit (no UI), else, parked only, a deep link.
 *
 * Network, disk and Keystore work runs on [io]; every public call returns at once. Logs carry counts and outcomes
 * only: never titles, uris, tokens or responses.
 */
internal class MusicPicksImpl(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val clock: Clock,
    private val media: MediaRepository,
    private val account: PicksAccount,
    private val api: SpotifyLibraryApi,
    private val store: PicksStore,
    private val covers: CoverSource,
    private val player: PlayOnCar,
    private val homeVisible: StateFlow<Boolean>,
    /** Whether the unit has internet; going from offline to online refreshes the lists that haven't loaded. */
    private val online: Flow<Boolean> = emptyFlow(),
    private val gate: RefreshGate = RefreshGate(),
    private val log: (String) -> Unit = { Log.i(TAG, it) },
) : MusicPicks {

    private val lists: Map<PickTab, MutableStateFlow<PickList>> =
        PickTab.entries.associateWith { MutableStateFlow<PickList>(PickList.Loading) }
    private val readOnly: Map<PickTab, StateFlow<PickList>> = lists.mapValues { it.value.asStateFlow() }

    /** One fetch per list at a time. */
    private val fetching: Map<PickTab, Mutex> = WEB_TABS.associateWith { Mutex() }

    /** The last good Web API lists (what [store] holds). Guarded by itself. */
    private val saved = HashMap<PickTab, List<Pick>>()

    /** Fetches wait for the disk copy, so a slow restore never overwrites a fresher list. */
    private val restored = CompletableDeferred<Unit>()
    private val started = AtomicBoolean(false)

    /** Taps play one after another; a newer tap makes an older one that hasn't started yet moot. */
    private val playing = Mutex()
    private val playGeneration = AtomicLong(0)

    @Volatile
    private var queue: List<QueueItem> = emptyList()

    /** A list that failed for a passing reason (offline, Keystore not ready, server error) tries again on its own. */
    private val retryJobs = HashMap<PickTab, Job>()
    private val retryCounts = HashMap<PickTab, Int>()

    override fun list(tab: PickTab): StateFlow<PickList> = readOnly.getValue(tab)

    /** Restores the cached lists and starts the triggers. Idempotent; called from MediaModule.start, off the main thread. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch(io) {
            restore()
            WEB_TABS.forEach { tab -> launch { refreshNow(tab, Trigger.START) } }
        }
        scope.launch { media.state.collect(::onMedia) }
        scope.launch {
            val tracks = media.state.map { s -> s?.let { TrackKey(it.appPackage, it.title, it.artist) } }.distinctUntilChanged()
            var wasVisible = false
            combine(tracks, homeVisible) { track, visible -> track to visible }
                .distinctUntilChanged()
                .collect { (track, visible) ->
                    val cameIntoView = visible && !wasVisible
                    wasVisible = visible
                    if (!visible) return@collect
                    // Home back in view refreshes both lists. A track change refreshes Recent only when Spotify plays
                    // (nothing else reaches "recently played"), and the playlists on a longer interval.
                    val trigger = if (cameIntoView) Trigger.VISIBLE else Trigger.TRACK
                    if (cameIntoView || track?.app == Packages.SPOTIFY) launch(io) { refreshNow(PickTab.RECENT, trigger) }
                    launch(io) { refreshNow(PickTab.PLAYLISTS, trigger) }
                }
        }
        scope.launch {
            var wasOnline = true
            online.distinctUntilChanged().collect { isOnline ->
                if (isOnline && !wasOnline) WEB_TABS.forEach { tab -> launch(io) { refreshNow(tab, Trigger.ONLINE) } }
                wasOnline = isOnline
            }
        }
        scope.launch {
            var wasSignedIn = false
            account.isSignedIn.collect { signedIn ->
                when {
                    signedIn -> WEB_TABS.filter { lists.getValue(it).value == PickList.NeedsSignIn }
                        .forEach { tab -> launch(io) { refreshNow(tab, Trigger.SIGN_IN) } }
                    wasSignedIn -> launch(io) { onSignedOut() }
                }
                wasSignedIn = signedIn
            }
        }
    }

    override fun refresh(tab: PickTab) {
        if (tab !in WEB_TABS) return
        scope.launch(io) { refreshNow(tab, Trigger.CHIP) }
    }

    override fun play(pick: Pick) {
        when (pick.kind) {
            Pick.Kind.QUEUE_ITEM -> {
                val id = pick.queueId ?: return
                // The repository re-checks the item against the live queue (ids can be renumbered) before skipping.
                val item = queue.firstOrNull { it.id == id } ?: QueueItem(pick.title, pick.subtitle.ifBlank { null }, id = id)
                media.skipToQueueItem(item)
            }
            Pick.Kind.TRACK, Pick.Kind.PLAYLIST -> {
                val generation = playGeneration.incrementAndGet()
                scope.launch(io) {
                    playing.withLock {
                        if (generation != playGeneration.get()) return@withLock
                        val route = try {
                            player.play(pick)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            log("Play on car failed: ${e.javaClass.simpleName}")
                            PlayRoute.FAILED
                        }
                        log("Play ${pick.kind.name.lowercase()} on car: ${route.name.lowercase()}")
                    }
                }
            }
        }
    }

    override fun signIn() = account.openSignIn()

    override suspend fun cover(url: String, sizePx: Int): ImageBitmap? {
        if (url.startsWith(PicksMapping.QUEUE_ART_SCHEME)) return PicksMapping.queueArt(queue, url)
        return covers.cover(url, sizePx)
    }

    private fun onMedia(state: MediaState?) {
        val q = state?.queue.orEmpty()
        queue = q
        val picks = PicksMapping.upNext(q)
        lists.getValue(PickTab.UP_NEXT).value = if (picks.isEmpty()) PickList.Empty else PickList.Ready(picks)
    }

    private fun restore() {
        try {
            val cached = store.load()
            synchronized(saved) { saved.putAll(cached) }
            for ((tab, picks) in cached) {
                lists.getValue(tab).compareAndSet(PickList.Loading, PickList.Ready(picks, stale = true))
            }
            if (cached.isNotEmpty()) log("Restored ${cached.values.sumOf { it.size }} cached covers")
        } catch (e: Exception) {
            log("Cached lists unreadable: ${e.javaClass.simpleName}")
        } finally {
            restored.complete(Unit)
        }
    }

    private suspend fun refreshNow(tab: PickTab, trigger: Trigger) {
        restored.await()
        val flow = lists.getValue(tab)
        if (!account.isConfigured) {
            flow.value = PickList.Empty
            return
        }
        val lock = fetching.getValue(tab)
        if (!lock.tryLock()) return
        try {
            when (val scopes = api.grantedScopes()) {
                is ApiResult.Ok -> if (!scopes.value.containsAll(requiredScopes(tab))) return needsSignIn(tab, "scope missing", wipe = true)
                ApiResult.SignedOut -> return needsSignIn(tab, "signed out", wipe = true)
                else -> return failedForNow(tab) // the Keystore isn't ready yet (just after boot): try again shortly
            }
            val becameLoadable = flow.value == PickList.NeedsSignIn || trigger == Trigger.SIGN_IN
            // A retry, or the network coming back, may run sooner than the minute for a list that has no fresh copy.
            val catchingUp = (trigger == Trigger.RETRY || trigger == Trigger.ONLINE) && !flow.value.isFresh()
            val interval = if (tab == PickTab.PLAYLISTS && trigger == Trigger.TRACK) PLAYLISTS_BACKGROUND_INTERVAL_MS else RefreshGate.MIN_INTERVAL_MS
            if (!gate.admit(tab, clock.nowMs(), force = becameLoadable || catchingUp, intervalMs = interval)) {
                if (trigger == Trigger.RETRY) scheduleRetry(tab) // held back (a 429's Retry-After): keep trying later
                return
            }
            if (flow.value == PickList.NeedsSignIn) flow.value = PickList.Loading
            apply(tab, fetch(tab))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("${tab.label} refresh failed: ${e.javaClass.simpleName}")
            markStale(tab, keepLoading = false)
        } finally {
            lock.unlock()
        }
    }

    private suspend fun fetch(tab: PickTab): ApiResult<List<Pick>> = when (tab) {
        PickTab.RECENT -> api.recentlyPlayed(PicksMapping.FETCH_LIMIT).map(PicksMapping::recent)
        PickTab.PLAYLISTS -> api.playlists(PicksMapping.FETCH_LIMIT).map(PicksMapping::playlists)
        PickTab.UP_NEXT -> ApiResult.Ok(emptyList())
    }

    private fun apply(tab: PickTab, result: ApiResult<List<Pick>>) {
        when (result) {
            is ApiResult.Ok -> {
                val picks = result.value
                lists.getValue(tab).value = if (picks.isEmpty()) PickList.Empty else PickList.Ready(picks)
                persist(tab, picks)
                cancelRetry(tab)
                log("${tab.label}: ${picks.size} covers")
            }
            ApiResult.SignedOut -> needsSignIn(tab, "signed out", wipe = true)
            is ApiResult.Http -> when (result.code) {
                // 401 after a successful refresh, or 403: the token can't read this list; a fresh consent fixes both.
                // The account may still be fine (a clock that is wrong until GPS syncs), so the offline copy stays.
                401, 403 -> needsSignIn(tab, "HTTP ${result.code}", wipe = false)
                429 -> {
                    gate.backOff(tab, clock.nowMs(), result.retryAfterSec)
                    log("${tab.label}: rate limited")
                    failedForNow(tab)
                }
                else -> {
                    log("${tab.label}: HTTP ${result.code}, kept the cached copy")
                    failedForNow(tab)
                }
            }
            is ApiResult.Network -> {
                log("${tab.label}: offline, kept the cached copy")
                failedForNow(tab)
            }
        }
    }

    /** A passing failure: keep what is shown (a list that never loaded keeps loading) and try again on a back-off. */
    private fun failedForNow(tab: PickTab) {
        markStale(tab, keepLoading = true)
        scheduleRetry(tab)
    }

    /**
     * Keeps what is shown, marked stale. A list that never loaded keeps its placeholders while a retry is due
     * ([keepLoading]: offline, Keystore not ready), rather than claiming "Nothing played lately"; after an unexpected
     * error it shows as empty.
     */
    private fun markStale(tab: PickTab, keepLoading: Boolean) {
        lists.getValue(tab).value = when (val now = lists.getValue(tab).value) {
            is PickList.Ready -> now.copy(stale = true)
            PickList.Loading -> if (keepLoading) PickList.Loading else PickList.Empty
            else -> now
        }
    }

    /** Retries after [RETRY_DELAYS_MS] (5 s, 15 s, then every minute) while Home is in view, until the list loads. */
    private fun scheduleRetry(tab: PickTab) {
        synchronized(retryJobs) {
            if (retryJobs[tab]?.isActive == true) return
            val n = retryCounts[tab] ?: 0
            retryCounts[tab] = n + 1
            val wait = RETRY_DELAYS_MS[minOf(n, RETRY_DELAYS_MS.lastIndex)]
            retryJobs[tab] = scope.launch(io) {
                delay(wait)
                homeVisible.first { it }
                synchronized(retryJobs) { retryJobs.remove(tab) }
                refreshNow(tab, Trigger.RETRY)
            }
        }
    }

    private fun cancelRetry(tab: PickTab) {
        synchronized(retryJobs) {
            retryCounts.remove(tab)
            retryJobs.remove(tab)
        }?.cancel()
    }

    private fun PickList.isFresh() = this is PickList.Ready && !stale || this == PickList.Empty

    /**
     * [wipe]: the account is gone or the token lacks the scope, so the offline copy goes too. A single 401 or 403
     * keeps it (it shows again once the list loads).
     */
    private fun needsSignIn(tab: PickTab, why: String, wipe: Boolean) {
        val flow = lists.getValue(tab)
        if (flow.value != PickList.NeedsSignIn) log("${tab.label}: needs sign-in ($why)")
        flow.value = PickList.NeedsSignIn
        cancelRetry(tab)
        if (wipe) persist(tab, emptyList())
    }

    private fun onSignedOut() {
        WEB_TABS.forEach {
            cancelRetry(it)
            lists.getValue(it).value = PickList.NeedsSignIn
        }
        synchronized(saved) { saved.clear() }
        runCatching { store.clear() }
        runCatching { covers.clear() }
        log("Signed out: cached lists and covers cleared")
    }

    private fun persist(tab: PickTab, picks: List<Pick>) {
        val snapshot = synchronized(saved) {
            if (picks.isEmpty()) {
                if (saved.remove(tab) == null) return
            } else {
                if (saved[tab] == picks) return
                saved[tab] = picks
            }
            HashMap(saved)
        }
        try {
            store.save(snapshot)
        } catch (e: Exception) {
            log("Cached lists not saved: ${e.javaClass.simpleName}")
        }
    }

    private data class TrackKey(val app: String, val title: String, val artist: String?)

    private enum class Trigger { START, CHIP, TRACK, VISIBLE, SIGN_IN, RETRY, ONLINE }

    private val PickTab.label: String
        get() = when (this) {
            PickTab.UP_NEXT -> "Up next"
            PickTab.RECENT -> "Recent"
            PickTab.PLAYLISTS -> "Playlists"
        }

    companion object {
        private const val TAG = "MusicPicks"

        /** Track changes refresh the playlists at most this often (they rarely change while driving). */
        const val PLAYLISTS_BACKGROUND_INTERVAL_MS = 10 * 60_000L

        val WEB_TABS = listOf(PickTab.RECENT, PickTab.PLAYLISTS)

        /** Back-off of the automatic retries after a passing failure; the last one repeats. */
        val RETRY_DELAYS_MS = longArrayOf(5_000L, 15_000L, 60_000L)

        /** What the token must carry for [tab]. */
        fun requiredScopes(tab: PickTab): Set<String> = when (tab) {
            PickTab.RECENT -> setOf(Pkce.SCOPE_RECENTLY_PLAYED)
            PickTab.PLAYLISTS -> setOf(Pkce.SCOPE_PLAYLISTS_PRIVATE, Pkce.SCOPE_PLAYLISTS_COLLABORATIVE)
            PickTab.UP_NEXT -> emptySet()
        }

        /** The production instance: the handoff's Web API client and device rules, the app's caches. */
        fun create(graph: AppServices): MusicPicksImpl {
            val env = graph.env
            val context = env.context
            val handoff = graph.spotify as? SpotifyHandoffImpl
            val spotify = HandoffBackedSpotify(graph, handoff, context, env.dispatchers.main)
            val api: SpotifyLibraryApi = handoff?.let { LazyLibraryApi { it.api } } ?: SignedOutLibrary
            return MusicPicksImpl(
                scope = env.scope,
                io = env.dispatchers.io,
                clock = env.clock,
                media = graph.media,
                account = spotify,
                api = api,
                store = FilePicksStore { File(context.noBackupFilesDir, FilePicksStore.FILE_NAME) },
                covers = CoverLoader(
                    httpClient = { OkHttpSpotifyApi.sharedClient },
                    dir = { File(context.cacheDir, CoverLoader.DIR_NAME) },
                    io = env.dispatchers.io,
                    scope = env.scope,
                ),
                player = PlayOnCar(
                    api = api,
                    car = spotify,
                    scope = env.scope,
                    deepLink = spotify::openDeepLink,
                    // Unknown speed counts as moving (fail closed, like the lockouts): the deep link covers the map.
                    parked = { graph.driving.state.value.let { !it.moving && it.speedSource != SpeedSource.NONE } },
                    sleep = { delay(it) },
                ),
                homeVisible = graph.homeVisible,
                online = graph.connectivity.state.map { it.internet },
            )
        }
    }
}

private fun <T, R> ApiResult<T>.map(transform: (T) -> R): ApiResult<R> = when (this) {
    is ApiResult.Ok -> ApiResult.Ok(transform(value))
    is ApiResult.Http -> this
    is ApiResult.Network -> this
    ApiResult.SignedOut -> ApiResult.SignedOut
}

/** The account and the car's Connect device through the existing handoff (its sign-in, device rules and learning). */
private class HandoffBackedSpotify(
    private val graph: AppServices,
    private val handoff: SpotifyHandoffImpl?,
    private val context: Context,
    private val main: CoroutineDispatcher,
) : PicksAccount, CarSpotify {

    private val session = SpotifySessionPlayer(context, main, graph.env.scope)

    override val isConfigured: Boolean get() = handoff?.isConfigured == true
    override val isSignedIn: StateFlow<Boolean> get() = graph.spotify.isSignedIn

    override fun openSignIn() {
        graph.env.scope.launch(main) {
            start(graph.spotify.signInIntent(context))
        }
    }

    override fun matcher(): DeviceMatcher = handoff?.unitMatcher() ?: DeviceMatcher(emptyList())

    override suspend fun startSpotify(): Boolean = handoff?.startSpotifyForConnect() ?: false

    override fun remember(match: DeviceMatch) {
        handoff?.rememberUnitDevice(match)
    }

    override suspend fun playInBackground(uri: String): Boolean = session.play(uri)

    /** `ACTION_VIEW spotify:…` into the unit's Spotify app, which opens it full screen: [PlayOnCar] uses it parked only. */
    suspend fun openDeepLink(uri: String): Boolean = withContext(main) {
        start(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(Packages.SPOTIFY))
    }

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        Log.w("MusicPicks", "No activity for the Spotify intent")
        false
    } catch (e: SecurityException) {
        Log.w("MusicPicks", "Spotify intent refused")
        false
    }
}

/** The handoff's client, created on first use (its construction touches the token store). */
private class LazyLibraryApi(private val create: () -> SpotifyLibraryApi) : SpotifyLibraryApi {
    private val api by lazy(create)
    override suspend fun grantedScopes() = api.grantedScopes()
    override suspend fun recentlyPlayed(limit: Int) = api.recentlyPlayed(limit)
    override suspend fun playlists(limit: Int) = api.playlists(limit)
    override suspend fun devices() = api.devices()
    override suspend fun play(deviceId: String, request: PlayRequest) = api.play(deviceId, request)
}

/** No Spotify in this graph (a test or a build without the handoff): every list asks for sign-in. */
private object SignedOutLibrary : SpotifyLibraryApi {
    override suspend fun grantedScopes(): ApiResult<Set<String>> = ApiResult.SignedOut
    override suspend fun recentlyPlayed(limit: Int): ApiResult<RecentlyPlayedResponse> = ApiResult.SignedOut
    override suspend fun playlists(limit: Int): ApiResult<PlaylistsResponse> = ApiResult.SignedOut
    override suspend fun devices(): ApiResult<List<SpotifyDevice>> = ApiResult.SignedOut
    override suspend fun play(deviceId: String, request: PlayRequest): ApiResult<Unit> = ApiResult.SignedOut
}
