package app.clahome.system

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.util.Log
import androidx.core.content.ContextCompat
import app.clahome.core.AppServices
import app.clahome.core.WeatherCondition
import app.clahome.core.WeatherProvider
import app.clahome.core.WeatherState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Open-Meteo response and WMO weather codes. Pure, unit-tested. */
object OpenMeteo {
    @Serializable
    internal data class Response(val current: Current? = null)

    @Serializable
    internal data class Current(
        @SerialName("temperature_2m") val temperature: Float? = null,
        @SerialName("weather_code") val weatherCode: Int? = null,
        @SerialName("is_day") val isDay: Int? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun url(lat: Double, lon: Double): String = String.format(
        Locale.US,
        "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f&current=temperature_2m,weather_code,is_day&timezone=auto",
        lat,
        lon,
    )

    /** The state plus the raw WMO code (kept for the cache). */
    fun parse(body: String, nowWallMs: Long): Pair<WeatherState, Int>? {
        val c = json.decodeFromString(Response.serializer(), body).current ?: return null
        val code = c.weatherCode ?: return null
        val (condition, label) = describe(code)
        return WeatherState(c.temperature, condition, label, isDay = c.isDay != 0, updatedAtWallMs = nowWallMs) to code
    }

    fun describe(code: Int): Pair<WeatherCondition, String> = when (code) {
        0 -> WeatherCondition.CLEAR to "Clear"
        1 -> WeatherCondition.CLEAR to "Mainly clear"
        2 -> WeatherCondition.PARTLY_CLOUDY to "Partly cloudy"
        3 -> WeatherCondition.CLOUDY to "Cloudy"
        45, 48 -> WeatherCondition.FOG to "Fog"
        51, 53, 55, 56, 57 -> WeatherCondition.DRIZZLE to "Drizzle"
        61, 63, 65, 66, 67 -> WeatherCondition.RAIN to "Rain"
        80, 81, 82 -> WeatherCondition.RAIN to "Showers"
        71, 73, 75, 77, 85, 86 -> WeatherCondition.SNOW to "Snow"
        95, 96, 99 -> WeatherCondition.THUNDERSTORM to "Thunderstorm"
        else -> WeatherCondition.UNKNOWN to "—"
    }

    @Serializable
    internal data class Cached(
        val tempC: Float? = null,
        val code: Int,
        val isDay: Boolean = true,
        val atWallMs: Long,
    )

    internal fun encode(state: WeatherState, code: Int): String =
        json.encodeToString(Cached.serializer(), Cached(state.tempC, code, state.isDay, state.updatedAtWallMs))

    internal fun decode(text: String): Pair<WeatherState, Int>? = runCatching {
        val c = json.decodeFromString(Cached.serializer(), text)
        val (condition, label) = describe(c.code)
        WeatherState(c.tempC, condition, label, c.isDay, c.atWallMs, stale = false) to c.code
    }.getOrNull()
}

/**
 * Refresh and cache rules, pure and unit-tested. Ages use the wall clock (the cache survives reboots), which can
 * be wrong right after a cold boot: a timestamp in the future counts as expired, never as fresh.
 */
internal object WeatherRules {
    const val REFRESH_MS = 30 * 60_000L
    const val RETRY_MS = 2 * 60_000L

    /** A cached reading older than this is not shown at all (it would mislead more than help). */
    const val MAX_CACHE_AGE_MS = 12 * 60 * 60_000L

    private fun age(state: WeatherState, nowWallMs: Long): Long = nowWallMs - state.updatedAtWallMs

    fun fromCache(cached: WeatherState, nowWallMs: Long): WeatherState? {
        val age = age(cached, nowWallMs)
        if (age > MAX_CACHE_AGE_MS) return null
        return cached.copy(stale = age < 0 || age >= REFRESH_MS)
    }

    fun needsRefresh(state: WeatherState?, nowWallMs: Long): Boolean {
        if (state == null || state.stale) return true
        val age = age(state, nowWallMs)
        return age < 0 || age >= REFRESH_MS
    }

    /** How long to wait before checking again: until the reading expires, or [RETRY_MS] after a failure. */
    fun nextCheckMs(state: WeatherState?, nowWallMs: Long): Long {
        if (state == null || state.stale) return RETRY_MS
        val age = age(state, nowWallMs)
        if (age < 0) return RETRY_MS
        return (REFRESH_MS - age).coerceIn(RETRY_MS, REFRESH_MS)
    }
}

/**
 * Weather for the time card: Open-Meteo (no key) by the last known location, refreshed every 30 min while
 * Home is visible and the unit is awake, cached across restarts, offline-safe (serves the cache as stale).
 */
internal class WeatherProviderImpl(private val graph: AppServices) : WeatherProvider {

    private val context = graph.env.context
    private val _state = MutableStateFlow<WeatherState?>(null)
    override val state: StateFlow<WeatherState?> = _state.asStateFlow()

    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
    }
    private val fetchLock = Mutex()

    fun start() {
        graph.env.scope.launch(graph.env.dispatchers.io) {
            prefs.getString(KEY_CACHE, null)?.let(OpenMeteo::decode)?.let { (s, _) ->
                _state.value = WeatherRules.fromCache(s, System.currentTimeMillis())
            }
            combine(graph.homeVisible, graph.stockEvents.status) { visible, stock -> visible && !stock.standby }
                .distinctUntilChanged()
                .collectLatest { active ->
                    while (active) {
                        if (WeatherRules.needsRefresh(_state.value, System.currentTimeMillis())) fetch()
                        delay(WeatherRules.nextCheckMs(_state.value, System.currentTimeMillis()))
                    }
                }
        }
    }

    override fun refresh() {
        graph.env.scope.launch(graph.env.dispatchers.io) { fetch() }
    }

    private suspend fun fetch() = fetchLock.withLock {
        val location = lastLocation() ?: cachedLocation() ?: return@withLock
        val now = System.currentTimeMillis()
        val result = withContext(graph.env.dispatchers.io) {
            try {
                http.newCall(Request.Builder().url(OpenMeteo.url(location.first, location.second).toHttpUrl()).build()).execute().use { r ->
                    if (!r.isSuccessful) null else r.body?.string()
                }
            } catch (e: IOException) {
                null
            }
        }
        val parsed = result?.let { body -> runCatching { OpenMeteo.parse(body, now) }.getOrNull() }
        if (parsed != null) {
            val (weather, code) = parsed
            _state.value = weather
            prefs.edit().putString(KEY_CACHE, OpenMeteo.encode(weather, code)).apply()
        } else {
            Log.i(TAG, "Weather refresh failed; serving cache")
            _state.value = _state.value?.copy(stale = true)
        }
    }

    @SuppressLint("MissingPermission") // Checked first.
    private fun lastLocation(): Pair<Double, Double>? {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val best: Location = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time } ?: return null
        // Rounded: weather doesn't need more, and the cache then holds no precise location.
        val lat = Math.round(best.latitude * 100) / 100.0
        val lon = Math.round(best.longitude * 100) / 100.0
        prefs.edit().putString(KEY_LOCATION, "$lat,$lon").apply()
        return lat to lon
    }

    private fun cachedLocation(): Pair<Double, Double>? {
        val parts = prefs.getString(KEY_LOCATION, null)?.split(',') ?: return null
        val lat = parts.getOrNull(0)?.toDoubleOrNull() ?: return null
        val lon = parts.getOrNull(1)?.toDoubleOrNull() ?: return null
        return lat to lon
    }

    private companion object {
        const val TAG = "Weather"
        const val PREFS = "weather"
        const val KEY_CACHE = "cache"
        const val KEY_LOCATION = "location"
    }
}
