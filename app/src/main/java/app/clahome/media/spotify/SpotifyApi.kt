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
            when (val r = refresh(current)) {
                is ApiResult.Ok -> result = call(request, r.value.accessToken, parse)
                ApiResult.SignedOut -> return@withContext ApiResult.SignedOut
                else -> Unit // keep the 401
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
        return when (val r = token(form, previousRefresh = now.refreshToken)) {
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

    private suspend fun token(form: FormBody, previousRefresh: String?): ApiResult<Unit> = withContext<ApiResult<Unit>>(io) {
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
                tokens.save(SpotifyTokens(t.accessToken, refresh, wallClock() + t.expiresIn * 1000))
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

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
