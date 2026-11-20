package app.clahome.media.spotify

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
 * OkHttp client for the Web API and the accounts token endpoint. HTTPS only, the platform trust store,
 * no interceptors that could log headers. Access tokens are refreshed shortly before expiry and once
 * more on a 401.
 */
class OkHttpSpotifyApi(
    private val clientId: String,
    private val tokens: TokenStore,
    private val io: CoroutineDispatcher,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val apiBase: HttpUrl = "https://api.spotify.com/v1/".toHttpUrl(),
    private val tokenUrl: HttpUrl = Pkce.TOKEN_URL.toHttpUrl(),
    private val http: OkHttpClient = defaultClient(),
) : SpotifyApi {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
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
    )

    private fun get(path: String) = Request.Builder().url(apiBase.resolve(path)!!).get().build()

    private suspend fun <T> authorized(request: Request, parse: (String, Int) -> T): ApiResult<T> = withContext(io) {
        var current = tokens.load() ?: return@withContext ApiResult.SignedOut
        if (current.expiresAtWallMs - wallClock() < EXPIRY_MARGIN_MS) {
            when (val r = refresh(current)) {
                is ApiResult.Ok -> current = tokens.load() ?: return@withContext ApiResult.SignedOut
                is ApiResult.Http -> return@withContext ApiResult.Http(r.code, r.retryAfterSec)
                is ApiResult.Network -> return@withContext ApiResult.Network(r.reason)
                ApiResult.SignedOut -> return@withContext ApiResult.SignedOut
            }
        }
        var result = call(request, current.accessToken, parse)
        if (result is ApiResult.Http && result.code == 401) {
            // Token revoked or expired early: one refresh, one retry.
            if (refresh(current) is ApiResult.Ok) {
                val fresh = tokens.load() ?: return@withContext ApiResult.SignedOut
                result = call(request, fresh.accessToken, parse)
            }
        }
        result
    }

    private fun <T> call(request: Request, accessToken: String, parse: (String, Int) -> T): ApiResult<T> = try {
        http.newCall(request.newBuilder().header("Authorization", "Bearer $accessToken").build()).execute().use { r ->
            if (r.isSuccessful) ApiResult.Ok(parse(r.body?.string().orEmpty(), r.code)) else r.httpError()
        }
    } catch (e: IOException) {
        ApiResult.Network(e.javaClass.simpleName)
    } catch (e: kotlinx.serialization.SerializationException) {
        ApiResult.Network("bad response")
    } catch (e: IllegalArgumentException) {
        ApiResult.Network("bad response")
    }

    private suspend fun refresh(stale: SpotifyTokens): ApiResult<Unit> = refreshLock.withLock {
        // Another caller may have refreshed while we waited.
        val now = tokens.load() ?: return ApiResult.SignedOut
        if (now.accessToken != stale.accessToken && now.expiresAtWallMs - wallClock() > EXPIRY_MARGIN_MS) return ApiResult.Ok(Unit)
        token(
            FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", now.refreshToken)
                .add("client_id", clientId)
                .build(),
            previousRefresh = now.refreshToken,
        )
    }

    private suspend fun token(form: FormBody, previousRefresh: String?): ApiResult<Unit> = withContext(io) {
        try {
            http.newCall(Request.Builder().url(tokenUrl).post(form).build()).execute().use { r ->
                if (!r.isSuccessful) {
                    // 400 invalid_grant on refresh = revoked: sign out quietly.
                    if (previousRefresh != null && r.code == 400) tokens.clear()
                    return@withContext r.httpError()
                }
                val t = json.decodeFromString(TokenResponse.serializer(), r.body?.string().orEmpty())
                val refresh = t.refreshToken ?: previousRefresh ?: return@withContext ApiResult.Http(r.code)
                tokens.save(SpotifyTokens(t.accessToken, refresh, wallClock() + t.expiresIn * 1000))
                ApiResult.Ok(Unit)
            }
        } catch (e: IOException) {
            ApiResult.Network(e.javaClass.simpleName)
        } catch (e: kotlinx.serialization.SerializationException) {
            ApiResult.Network("bad token response")
        } catch (e: IllegalArgumentException) {
            ApiResult.Network("bad token response")
        }
    }

    private fun Response.httpError() = ApiResult.Http(code, header("Retry-After")?.trim()?.toLongOrNull())

    companion object {
        private val JSON = "application/json".toMediaType()
        private const val EXPIRY_MARGIN_MS = 60_000L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
