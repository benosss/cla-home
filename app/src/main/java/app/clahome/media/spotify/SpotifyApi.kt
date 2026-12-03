package app.clahome.media.spotify

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The slice of the Spotify Web API the handoff needs. Faked in unit tests. */
interface SpotifyApi {
    /** null value = 204, nothing is playing anywhere. */
    suspend fun player(): ApiResult<PlayerState?>
    suspend fun devices(): ApiResult<List<SpotifyDevice>>
    suspend fun transfer(deviceId: String): ApiResult<Unit>
}

/**
 * The slice of the Web API the music card's lists and "play on the car" need (spec round 3, section 5). Faked in
 * unit tests. Implemented by the same [OkHttpSpotifyApi] instance as the handoff, so token refreshes stay serialised
 * (two clients refreshing at once could each spend the same refresh token).
 */
interface SpotifyLibraryApi {
    /** The scopes the stored token carries (read locally, no network). [ApiResult.SignedOut] when there is none. */
    suspend fun grantedScopes(): ApiResult<Set<String>>

    /** `GET /me/player/recently-played?limit=[limit]`. */
    suspend fun recentlyPlayed(limit: Int): ApiResult<RecentlyPlayedResponse>

    /** `GET /me/playlists?limit=[limit]`: the owner's own and followed playlists. */
    suspend fun playlists(limit: Int): ApiResult<PlaylistsResponse>

    /**
     * `GET /search?type=track&limit=1`: the best match for a song known only by [title] and [artist] (the phone's
     * Bluetooth audio, whose module sends no art), for its album cover. No scope needed.
     */
    suspend fun searchTrack(title: String, artist: String?): ApiResult<SpotifyTrack?> = ApiResult.SignedOut

    suspend fun devices(): ApiResult<List<SpotifyDevice>>

    /** `PUT /me/player/play?device_id=[deviceId]`: transfers to that device if needed and plays [request] there. */
    suspend fun play(deviceId: String, request: PlayRequest): ApiResult<Unit>

    // ---- The Media page's playlist and album view (docs/CONTRACTS.md "Spotify Web API") ----

    /** `PUT /me/player/shuffle?state=[on]&device_id=[deviceId]`. */
    suspend fun shuffle(deviceId: String, on: Boolean): ApiResult<Unit> = ApiResult.SignedOut

    /** `GET /me/player`: what plays now and the context it was started from (null value = nothing anywhere). */
    suspend fun currentPlayback(): ApiResult<PlayerState?> = ApiResult.SignedOut

    /** `GET /playlists/{id}` (fields-filtered): its name, art and first page of songs. Private ones need playlist-read-private. */
    suspend fun playlist(id: String): ApiResult<PlaylistDetail> = ApiResult.SignedOut

    /** `GET /playlists/{id}/tracks?offset=&limit=` (fields-filtered), [limit] at most 100. */
    suspend fun playlistTracks(id: String, offset: Int, limit: Int): ApiResult<PlaylistTrackPage> = ApiResult.SignedOut

    /** `GET /albums/{id}`: the album, its art and its first page of songs. No scope needed. */
    suspend fun album(id: String): ApiResult<AlbumDetail> = ApiResult.SignedOut

    /** `GET /albums/{id}/tracks?offset=&limit=`, [limit] at most 50. */
    suspend fun albumTracks(id: String, offset: Int, limit: Int): ApiResult<AlbumTrackPage> = ApiResult.SignedOut
}

/** Both slices, as one signed-in account's client ([OkHttpSpotifyApi]) or the one in use ([ActiveAccountApi]). */
interface SpotifyClient : SpotifyApi, SpotifyLibraryApi

/**
 * The client of whichever account is in use, looked up per call ([current]), so a Bluetooth phone change switches every
 * caller (the handoff, the music card, the Media page) at once. Each account keeps its own client and token store, so
 * a token refresh that is in flight while the account changes still writes to the account it belongs to.
 */
class ActiveAccountApi(private val current: () -> SpotifyClient) : SpotifyClient {
    override suspend fun player() = current().player()
    override suspend fun devices() = current().devices()
    override suspend fun transfer(deviceId: String) = current().transfer(deviceId)
    override suspend fun grantedScopes() = current().grantedScopes()
    override suspend fun recentlyPlayed(limit: Int) = current().recentlyPlayed(limit)
    override suspend fun playlists(limit: Int) = current().playlists(limit)
    override suspend fun searchTrack(title: String, artist: String?) = current().searchTrack(title, artist)
    override suspend fun play(deviceId: String, request: PlayRequest) = current().play(deviceId, request)
    override suspend fun shuffle(deviceId: String, on: Boolean) = current().shuffle(deviceId, on)
    override suspend fun currentPlayback() = current().currentPlayback()
    override suspend fun playlist(id: String) = current().playlist(id)
    override suspend fun playlistTracks(id: String, offset: Int, limit: Int) = current().playlistTracks(id, offset, limit)
    override suspend fun album(id: String) = current().album(id)
    override suspend fun albumTracks(id: String, offset: Int, limit: Int) = current().albumTracks(id, offset, limit)
}

/**
 * OkHttp client for the Web API and the accounts token endpoint. HTTPS only (the manifest disables cleartext),
 * the platform trust store, no interceptors, nothing logged: tokens, the client id and response bodies never
 * reach logcat. Access tokens are refreshed shortly before expiry and once more on a 401. A refresh token that
 * Spotify rejects (revoked) signs the user out.
 */
class OkHttpSpotifyApi(
    private val clientId: String,
    private val tokens: TokenStore,
    private val io: CoroutineDispatcher,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val apiBase: HttpUrl = "https://api.spotify.com/v1/".toHttpUrl(),
    private val tokenUrl: HttpUrl = Pkce.TOKEN_URL.toHttpUrl(),
    private val http: OkHttpClient = sharedClient,
) : SpotifyClient {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
    private val refreshLock = Mutex()

    override suspend fun player(): ApiResult<PlayerState?> = authorized(get("me/player")) { body, code ->
        if (code == 204 || body.isBlank()) null else json.decodeFromString(PlayerState.serializer(), body)
    }

    override suspend fun devices(): ApiResult<List<SpotifyDevice>> = authorized(get("me/player/devices")) { body, _ ->
        json.decodeFromString(DevicesResponse.serializer(), body).devices
    }

    override suspend fun transfer(deviceId: String): ApiResult<Unit> {
        val payload = json.encodeToString(TransferRequest.serializer(), TransferRequest(listOf(deviceId), play = true))
        val request = Request.Builder().url(apiBase.resolve("me/player")!!).put(payload.toRequestBody(JSON)).build()
        return authorized(request) { _, _ -> }
    }

    override suspend fun grantedScopes(): ApiResult<Set<String>> = withContext<ApiResult<Set<String>>>(io) {
        when (val t = loadTokens()) {
            is ApiResult.Ok -> t.value?.let { ApiResult.Ok(it.grantedScopes()) } ?: ApiResult.SignedOut
            is ApiResult.Network -> ApiResult.Network(t.reason)
            else -> ApiResult.SignedOut
        }
    }

    override suspend fun recentlyPlayed(limit: Int): ApiResult<RecentlyPlayedResponse> {
        val url = apiBase.resolve("me/player/recently-played")!!.newBuilder()
            .addQueryParameter("limit", limit.coerceIn(1, MAX_PAGE).toString())
            .build()
        return authorized(Request.Builder().url(url).get().build()) { body, _ ->
            json.decodeFromString(RecentlyPlayedResponse.serializer(), body)
        }
    }

    override suspend fun searchTrack(title: String, artist: String?): ApiResult<SpotifyTrack?> {
        val q = buildString {
            append("track:").append(title.trim())
            artist?.trim()?.takeIf { it.isNotEmpty() }?.let { append(" artist:").append(it) }
        }
        val url = apiBase.resolve("search")!!.newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("type", "track")
            .addQueryParameter("limit", "1")
            .build()
        return authorized(Request.Builder().url(url).get().build()) { body, _ ->
            json.decodeFromString(SearchResponse.serializer(), body).tracks?.items?.firstOrNull { it != null }
        }
    }

    override suspend fun playlists(limit: Int): ApiResult<PlaylistsResponse> {
        val url = apiBase.resolve("me/playlists")!!.newBuilder()
            .addQueryParameter("limit", limit.coerceIn(1, MAX_PAGE).toString())
            .build()
        return authorized(Request.Builder().url(url).get().build()) { body, _ ->
            json.decodeFromString(PlaylistsResponse.serializer(), body)
        }
    }

    override suspend fun play(deviceId: String, request: PlayRequest): ApiResult<Unit> {
        val url = apiBase.resolve("me/player/play")!!.newBuilder().addQueryParameter("device_id", deviceId).build()
        val payload = json.encodeToString(PlayRequest.serializer(), request)
        return authorized(Request.Builder().url(url).put(payload.toRequestBody(JSON)).build()) { _, _ -> }
    }

    override suspend fun shuffle(deviceId: String, on: Boolean): ApiResult<Unit> {
        val url = apiBase.resolve("me/player/shuffle")!!.newBuilder()
            .addQueryParameter("state", on.toString())
            .addQueryParameter("device_id", deviceId)
            .build()
        return authorized(Request.Builder().url(url).put(ByteArray(0).toRequestBody(null)).build()) { _, _ -> }
    }

    override suspend fun currentPlayback(): ApiResult<PlayerState?> = player()

    override suspend fun playlist(id: String): ApiResult<PlaylistDetail> {
        val url = apiBase.resolve("playlists/" + segment(id))!!.newBuilder()
            .addQueryParameter("fields", PLAYLIST_FIELDS)
            .addQueryParameter("additional_types", "track")
            .build()
        return authorized(Request.Builder().url(url).get().build()) { body, _ ->
            json.decodeFromString(PlaylistDetail.serializer(), body)
        }
    }

    override suspend fun playlistTracks(id: String, offset: Int, limit: Int): ApiResult<PlaylistTrackPage> {
        fun page(endpoint: String, fields: String?) = apiBase.resolve("playlists/" + segment(id) + "/" + endpoint)!!.newBuilder()
            .addQueryParameter("offset", offset.coerceAtLeast(0).toString())
            .addQueryParameter("limit", limit.coerceIn(1, MAX_PLAYLIST_PAGE).toString())
            .apply { if (fields != null) addQueryParameter("fields", fields) }
            .addQueryParameter("additional_types", "track")
            .build()
        val parse = { body: String, _: Int -> json.decodeFromString(PlaylistTrackPage.serializer(), body) }
        val result = authorized(Request.Builder().url(page("tracks", PAGE_FIELDS)).get().build(), parse)
        // Spotify renamed the endpoint to /items: when /tracks is gone or refused, ask the new one (unfiltered, its field
        // names differ). Car test 2026-11-24: /tracks answered 403 for the owner's own playlist.
        if (result is ApiResult.Http && (result.code == 403 || result.code == 404 || result.code == 410)) {
            return authorized(Request.Builder().url(page("items", null)).get().build(), parse)
        }
        // /tracks answered but its entries came back without songs (the filter names fields the response renamed):
        // the same page from /items, unfiltered.
        if (result is ApiResult.Ok && !result.value.items.isNullOrEmpty() && result.value.items!!.none { it?.song != null }) {
            val again = authorized(Request.Builder().url(page("items", null)).get().build(), parse)
            if (again is ApiResult.Ok) return again
        }
        return result
    }

    override suspend fun album(id: String): ApiResult<AlbumDetail> =
        authorized(Request.Builder().url(apiBase.resolve("albums/" + segment(id))!!).get().build()) { body, _ ->
            json.decodeFromString(AlbumDetail.serializer(), body)
        }

    override suspend fun albumTracks(id: String, offset: Int, limit: Int): ApiResult<AlbumTrackPage> {
        val url = apiBase.resolve("albums/" + segment(id) + "/tracks")!!.newBuilder()
            .addQueryParameter("offset", offset.coerceAtLeast(0).toString())
            .addQueryParameter("limit", limit.coerceIn(1, MAX_PAGE).toString())
            .build()
        return authorized(Request.Builder().url(url).get().build()) { body, _ ->
            json.decodeFromString(AlbumTrackPage.serializer(), body)
        }
    }

    /** A Spotify id as one path segment: base-62 only, so nothing in it can change the path. */
    private fun segment(id: String): String = id.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }

    /** `GET /me`: the account these tokens belong to (its user id and display name). */
    suspend fun me(): ApiResult<SpotifyUser> = authorized(get("me")) { body, _ -> json.decodeFromString(SpotifyUser.serializer(), body) }

    /** Exchanges the authorization code from the clahome://callback redirect and stores the tokens. */
    suspend fun exchangeCode(code: String, verifier: String): ApiResult<Unit> = token(
        FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", Pkce.REDIRECT_URI)
            .add("client_id", clientId)
            .add("code_verifier", verifier)
            .build(),
        previousRefresh = null,
        // Spotify always reports the granted scopes; if a response ever doesn't, what was asked for was granted.
        previousScopes = Pkce.SCOPES,
    )

    private fun get(path: String) = Request.Builder().url(apiBase.resolve(path)!!).get().build()

    private suspend fun <T> authorized(request: Request, parse: (String, Int) -> T): ApiResult<T> = withContext<ApiResult<T>>(io) {
        var current: SpotifyTokens = when (val t = loadTokens()) {
            is ApiResult.Ok -> t.value ?: return@withContext ApiResult.SignedOut
            is ApiResult.Network -> return@withContext ApiResult.Network(t.reason)
            else -> return@withContext ApiResult.SignedOut
        }
        if (current.expiresAtWallMs - wallClock() < EXPIRY_MARGIN_MS) {
            when (val r = refresh(current)) {
                is ApiResult.Ok -> current = r.value
                is ApiResult.Http -> return@withContext ApiResult.Http(r.code, r.retryAfterSec)
                is ApiResult.Network -> return@withContext ApiResult.Network(r.reason)
                ApiResult.SignedOut -> return@withContext ApiResult.SignedOut
            }
        }
        var result = call(request, current.accessToken, parse)
        if (result is ApiResult.Http && result.code == 401) {
            // Token revoked or expired early: one refresh, one retry.
            // A refresh that can't complete (no connection, the token server's own error) says nothing about the
            // account: report that, not the 401, so callers keep their cached data and retry instead of signing out.
            result = when (val r = refresh(current)) {
                is ApiResult.Ok -> call(request, r.value.accessToken, parse)
                ApiResult.SignedOut -> return@withContext ApiResult.SignedOut
                is ApiResult.Network -> ApiResult.Network(r.reason)
                is ApiResult.Http -> ApiResult.Network("token refresh HTTP ${r.code}")
            }
        }
        result
    }

    private fun loadTokens(): ApiResult<SpotifyTokens?> = try {
        ApiResult.Ok(tokens.load())
    } catch (e: TokenStoreUnavailable) {
        ApiResult.Network("token store unavailable")
    }

    private fun <T> call(request: Request, accessToken: String, parse: (String, Int) -> T): ApiResult<T> = try {
        http.newCall(request.newBuilder().header("Authorization", "Bearer $accessToken").build()).execute().use { r ->
            if (r.isSuccessful) ApiResult.Ok(parse(r.body?.string().orEmpty(), r.code)) else r.httpError()
        }
    } catch (e: IOException) {
        ApiResult.Network(e.javaClass.simpleName)
    } catch (e: SerializationException) {
        ApiResult.Network("bad response")
    } catch (e: IllegalArgumentException) {
        ApiResult.Network("bad response")
    }

    /** Refreshes unless another caller already did; returns the tokens to use. */
    private suspend fun refresh(stale: SpotifyTokens): ApiResult<SpotifyTokens> = refreshLock.withLock { refreshLocked(stale) }

    private suspend fun refreshLocked(stale: SpotifyTokens): ApiResult<SpotifyTokens> {
        val now: SpotifyTokens = when (val t = loadTokens()) {
            is ApiResult.Ok -> t.value ?: return ApiResult.SignedOut
            is ApiResult.Network -> return ApiResult.Network(t.reason)
            else -> return ApiResult.SignedOut
        }
        if (now.accessToken != stale.accessToken && now.expiresAtWallMs - wallClock() > EXPIRY_MARGIN_MS) return ApiResult.Ok(now)
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", now.refreshToken)
            .add("client_id", clientId)
            .build()
        return when (val r = token(form, previousRefresh = now.refreshToken, previousScopes = now.scopes)) {
            is ApiResult.Ok -> when (val fresh = loadTokens()) {
                is ApiResult.Ok -> fresh.value?.let { ApiResult.Ok(it) } ?: ApiResult.SignedOut
                is ApiResult.Network -> ApiResult.Network(fresh.reason)
                else -> ApiResult.SignedOut
            }
            is ApiResult.Http -> ApiResult.Http(r.code, r.retryAfterSec)
            is ApiResult.Network -> ApiResult.Network(r.reason)
            ApiResult.SignedOut -> ApiResult.SignedOut
        }
    }

    private suspend fun token(form: FormBody, previousRefresh: String?, previousScopes: String?): ApiResult<Unit> = withContext<ApiResult<Unit>>(io) {
        try {
            http.newCall(Request.Builder().url(tokenUrl).post(form).build()).execute().use { r ->
                if (!r.isSuccessful) {
                    // 400 invalid_grant on refresh = the refresh token was revoked: sign out quietly.
                    if (previousRefresh != null && r.code == 400) {
                        tokens.clear()
                        return@withContext ApiResult.SignedOut
                    }
                    return@withContext r.httpError()
                }
                val t = json.decodeFromString(TokenResponse.serializer(), r.body?.string().orEmpty())
                val refresh = t.refreshToken ?: previousRefresh ?: return@withContext ApiResult.Http(r.code)
                val scopes = t.scope?.takeIf { it.isNotBlank() } ?: previousScopes
                tokens.save(SpotifyTokens(t.accessToken, refresh, wallClock() + t.expiresIn * 1000, scopes))
                ApiResult.Ok(Unit)
            }
        } catch (e: IOException) {
            ApiResult.Network(e.javaClass.simpleName)
        } catch (e: SerializationException) {
            ApiResult.Network("bad token response")
        } catch (e: IllegalArgumentException) {
            ApiResult.Network("bad token response")
        } catch (e: TokenStoreUnavailable) {
            ApiResult.Network("token store unavailable")
        }
    }

    private fun Response.httpError() = ApiResult.Http(code, header("Retry-After")?.trim()?.toLongOrNull())

    companion object {
        private val JSON = "application/json".toMediaType()
        private const val EXPIRY_MARGIN_MS = 60_000L
        private const val MAX_PAGE = 50
        private const val MAX_PLAYLIST_PAGE = 100

        /** One song as the Media page's rows need it: nothing else is downloaded. */
        private const val SONG_FIELDS = "uri,name,duration_ms,is_local,artists(name),album(uri,images)"

        /** A page of playlist songs, filtered to [SONG_FIELDS]. */
        const val PAGE_FIELDS = "total,next,items(track($SONG_FIELDS))"

        /** The playlist's name, art and first page of songs. */
        const val PLAYLIST_FIELDS = "uri,name,images,tracks($PAGE_FIELDS)"

        /** One connection pool for the Web API and the music card's cover downloads. */
        val sharedClient: OkHttpClient by lazy { defaultClient() }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
