package app.clahome.media.picks

import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.DeviceMatch
import app.clahome.media.spotify.DeviceMatcher
import app.clahome.media.spotify.PlayOffset
import app.clahome.media.spotify.PlayRequest
import app.clahome.media.spotify.Pkce
import app.clahome.media.spotify.SpotifyLibraryApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext

/** The car's own Spotify Connect device, found the way the handoff finds it ([app.clahome.media.spotify.SpotifyHandoffImpl]). */
internal interface CarSpotify {
    /** False when the build has no Spotify client id: no Web API at all. */
    val isConfigured: Boolean

    /** The handoff's device rules (pinned, remembered, name, weak heuristics). Called off the main thread. */
    fun matcher(): DeviceMatcher

    /** Starts Spotify on the unit in the background so it registers with Connect; true if it had to be started. */
    suspend fun startSpotify(): Boolean

    /** A play reached [match]: remember it under the handoff's learning rules. */
    fun remember(match: DeviceMatch)

    /**
     * Plays [uri] through the unit's Spotify media session (`playFromUri`), starting Spotify in the background if
     * needed. Shows no UI. True when the command was handed to Spotify's session.
     */
    suspend fun playInBackground(uri: String): Boolean
}

/** How a tap on a Recent or Playlist cover was carried out (for the fixed-string log line; never the uri). */
internal enum class PlayRoute {
    WEB_API,

    /** Spotify's media session on the unit (`playFromUri`): no UI. */
    MEDIA_SESSION,

    /** The `spotify:` deep link: opens Spotify full screen, so parked only. */
    DEEP_LINK,

    /** Withheld on purpose: moving with nothing quiet left to try, past the deadline, or the Web API call may have landed. */
    DROPPED,

    /** Parked and nothing could carry it out (no Spotify app). */
    FAILED,

    /** Not a Spotify track or playlist. */
    IGNORED,
}

/**
 * Plays a Recent track or a playlist on the car (spec round 3, section 5):
 * 1. `GET /me/player/devices` and pick this unit with the handoff's [DeviceMatcher]. If it isn't listed and Spotify
 *    isn't running here, start it in the background and list again (briefly: the owner is waiting).
 * 2. `PUT /me/player/play?device_id=<unit>` with `uris` for a track or `context_uri` for a playlist: Spotify moves
 *    playback to the car if needed and starts it.
 * 3. When the Web API can't do it (not configured, signed out, no playback scope, no device, an HTTP error such as
 *    403 non-Premium / 404 device gone / 429, offline), the uri goes to Spotify's media session on the unit
 *    ([CarSpotify.playInBackground]): no UI.
 * 4. Only if that fails too, and only while [parked], the `spotify:` uri is opened in the unit's Spotify app
 *    ([deepLink]). That starts a full-screen activity over everything, the Waze panel included, so it is never
 *    used while moving (A12, G3): the tap is dropped and logged instead.
 *
 * The Web API part has one deadline ([deadlineMs]) for the whole sequence, counted from the tap. It runs detached in
 * [scope], because a blocking OkHttp call can't be interrupted: past the deadline its result is ignored and the
 * attempt cancelled at its next suspension point. If the deadline passes after the play request was sent, or the
 * play request ends in [ApiResult.Network], the request may already have reached Spotify, so nothing else is tried
 * (a second start would restart the track). Past the deadline a screen is never opened, parked or not.
 */
internal class PlayOnCar(
    private val api: SpotifyLibraryApi,
    private val car: CarSpotify,
    private val scope: CoroutineScope,
    private val deepLink: suspend (String) -> Boolean,
    private val parked: () -> Boolean,
    private val sleep: suspend (Long) -> Unit,
    private val deviceAttempts: Int = 2,
    private val attemptDelayMs: Long = 1_500L,
    private val deadlineMs: Long = DEADLINE_MS,
    private val backgroundTimeoutMs: Long = BACKGROUND_PLAY_TIMEOUT_MS,
) {
    private enum class Web { PLAYED, MAYBE_SENT, UNAVAILABLE }

    suspend fun play(pick: Pick): PlayRoute {
        val request = requestFor(pick) ?: return PlayRoute.IGNORED
        return play(request, pick.key)
    }

    /**
     * Plays a song of a playlist or album in that context (the Media page): [trackUri] null = from the top. The quiet
     * fallback can't start a context at a song, so it plays the song itself (or the context, from the top).
     */
    suspend fun playInContext(contextUri: String, trackUri: String?, shuffle: Boolean?): PlayRoute {
        val request = requestForContext(contextUri, trackUri) ?: return PlayRoute.IGNORED
        return play(request, trackUri ?: contextUri, shuffle)
    }

    /**
     * Plays [request]; [fallbackUri] is what Spotify's media session (or, parked, the deep link) gets when the Web API
     * can't. [shuffle] non-null sets Spotify's shuffle on the unit right after a Web API play.
     */
    private suspend fun play(request: PlayRequest, fallbackUri: String, shuffle: Boolean? = null): PlayRoute {
        val uri = fallbackUri
        val sent = AtomicBoolean(false)
        // On the caller's dispatcher (io): the matcher reads preferences.
        val dispatcher = currentCoroutineContext()[ContinuationInterceptor] ?: EmptyCoroutineContext
        val web = scope.async(dispatcher) { viaWebApi(request, sent, shuffle) }
        val outcome = withTimeoutOrNull(deadlineMs) { web.await() }
        if (outcome == null) web.cancel()
        return when (outcome) {
            Web.PLAYED -> PlayRoute.WEB_API
            Web.MAYBE_SENT -> PlayRoute.DROPPED
            Web.UNAVAILABLE -> fallback(uri, screenAllowed = true)
            null -> if (sent.get()) PlayRoute.DROPPED else fallback(uri, screenAllowed = false)
        }
    }

    private suspend fun viaWebApi(request: PlayRequest, sent: AtomicBoolean, shuffle: Boolean?): Web = try {
        attempt(request, sent, shuffle)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Never let a bug here fail the caller's scope; the quiet fallback still runs.
        Web.UNAVAILABLE
    }

    private suspend fun attempt(request: PlayRequest, sent: AtomicBoolean, shuffle: Boolean?): Web {
        if (!car.isConfigured) return Web.UNAVAILABLE
        val scopes = api.grantedScopes()
        if (scopes !is ApiResult.Ok || Pkce.SCOPE_MODIFY_PLAYBACK !in scopes.value || Pkce.SCOPE_READ_PLAYBACK !in scopes.value) {
            return Web.UNAVAILABLE
        }
        val match = findUnit() ?: return Web.UNAVAILABLE
        val deviceId = match.device.id ?: return Web.UNAVAILABLE
        sent.set(true)
        return when (api.play(deviceId, request)) {
            is ApiResult.Ok -> {
                car.remember(match)
                // Best effort: the music already plays whatever this answers.
                if (shuffle != null) api.shuffle(deviceId, shuffle)
                Web.PLAYED
            }
            // The request may have reached Spotify before the connection dropped: starting it again would restart it.
            is ApiResult.Network -> Web.MAYBE_SENT
            else -> Web.UNAVAILABLE
        }
    }

    private suspend fun findUnit(): DeviceMatch? {
        val matcher = car.matcher()
        val before = (api.devices() as? ApiResult.Ok)?.value ?: return null
        matcher.pick(before, phone = null)?.let { return it }
        // Not listed: Spotify on the unit isn't running (or isn't registered yet). Start it once and look again.
        if (!car.startSpotify()) return null
        val seenBefore = before.mapNotNull { it.id }.toSet()
        for (attempt in 0 until deviceAttempts) {
            if (attempt > 0) sleep(attemptDelayMs)
            val devices = (api.devices() as? ApiResult.Ok)?.value ?: return null
            matcher.pick(devices, phone = null, seenBefore = seenBefore)?.let { return it }
        }
        return null
    }

    private suspend fun fallback(uri: String, screenAllowed: Boolean): PlayRoute {
        val quiet = try {
            withTimeoutOrNull(backgroundTimeoutMs) { car.playInBackground(uri) } == true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        if (quiet) return PlayRoute.MEDIA_SESSION
        // The deep link covers the Waze panel with Spotify's own screen: parked only, and never for a stale tap.
        if (!screenAllowed || !parked()) return PlayRoute.DROPPED
        return if (deepLink(uri)) PlayRoute.DEEP_LINK else PlayRoute.FAILED
    }

    companion object {
        /** The Web API part of a tap (token refresh, devices, starting Spotify, play) must finish within this. */
        const val DEADLINE_MS = 8_000L

        /** Handing the uri to Spotify's media session, including a background start of Spotify. */
        const val BACKGROUND_PLAY_TIMEOUT_MS = 5_000L

        /** The play body for [pick]; null for anything that isn't a Spotify track or playlist. */
        fun requestFor(pick: Pick): PlayRequest? = when (pick.kind) {
            Pick.Kind.TRACK -> if (pick.key.startsWith("spotify:track:")) PlayRequest(uris = listOf(pick.key)) else null
            Pick.Kind.PLAYLIST -> if (pick.key.startsWith("spotify:playlist:")) PlayRequest(contextUri = pick.key) else null
            Pick.Kind.QUEUE_ITEM -> null
        }

        /** The play body for a song of a playlist or album: the context, starting at [trackUri] when given. */
        fun requestForContext(contextUri: String, trackUri: String?): PlayRequest? {
            if (CollectionMapping.parse(contextUri) == null) return null
            val offset = trackUri?.takeIf { it.startsWith("spotify:track:") || it.startsWith("spotify:episode:") }?.let { PlayOffset(uri = it) }
            return PlayRequest(contextUri = contextUri.trim(), offset = offset)
        }
    }
}
