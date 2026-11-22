package app.clahome.media.picks

import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.DeviceMatch
import app.clahome.media.spotify.DeviceMatcher
import app.clahome.media.spotify.PlayRequest
import app.clahome.media.spotify.Pkce
import app.clahome.media.spotify.SpotifyLibraryApi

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
}

/** How a tap on a Recent or Playlist cover was carried out (for the fixed-string log line; never the uri). */
internal enum class PlayRoute { WEB_API, DEEP_LINK, FAILED, IGNORED }

/**
 * Plays a Recent track or a playlist on the car (spec round 3, section 5):
 * 1. `GET /me/player/devices` and pick this unit with the handoff's [DeviceMatcher]. If it isn't listed and Spotify
 *    isn't running here, start it in the background and list again (briefly: the owner is waiting).
 * 2. `PUT /me/player/play?device_id=<unit>` with `uris` for a track or `context_uri` for a playlist: Spotify moves
 *    playback to the car if needed and starts it.
 * 3. Whenever the Web API can't do it (not configured, signed out, the token lacks the playback scope, no device,
 *    any HTTP error such as 403 non-Premium / 404 device gone / 429, offline), the `spotify:` uri is opened in the
 *    unit's own Spotify app instead ([deepLink]).
 */
internal class PlayOnCar(
    private val api: SpotifyLibraryApi,
    private val car: CarSpotify,
    private val deepLink: suspend (String) -> Boolean,
    private val sleep: suspend (Long) -> Unit,
    private val deviceAttempts: Int = 2,
    private val attemptDelayMs: Long = 1_500L,
) {
    suspend fun play(pick: Pick): PlayRoute {
        val request = requestFor(pick) ?: return PlayRoute.IGNORED
        val uri = pick.key
        if (!car.isConfigured) return link(uri)
        val scopes = api.grantedScopes()
        if (scopes !is ApiResult.Ok || Pkce.SCOPE_MODIFY_PLAYBACK !in scopes.value || Pkce.SCOPE_READ_PLAYBACK !in scopes.value) {
            return link(uri)
        }
        val match = findUnit() ?: return link(uri)
        return when (api.play(match.device.id!!, request)) {
            is ApiResult.Ok -> {
                car.remember(match)
                PlayRoute.WEB_API
            }
            else -> link(uri)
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

    private suspend fun link(uri: String): PlayRoute = if (deepLink(uri)) PlayRoute.DEEP_LINK else PlayRoute.FAILED

    companion object {
        /** The play body for [pick]; null for anything that isn't a Spotify track or playlist. */
        fun requestFor(pick: Pick): PlayRequest? = when (pick.kind) {
            Pick.Kind.TRACK -> if (pick.key.startsWith("spotify:track:")) PlayRequest(uris = listOf(pick.key)) else null
            Pick.Kind.PLAYLIST -> if (pick.key.startsWith("spotify:playlist:")) PlayRequest(contextUri = pick.key) else null
            Pick.Kind.QUEUE_ITEM -> null
        }
    }
}
