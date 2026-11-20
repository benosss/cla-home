package app.clahome.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow

enum class ConnectionKind { SIM, WIFI, HOTSPOT, OFFLINE }

/**
 * Status row of the time card: bars, "SIM 4G" / "Wi-Fi" / "Hotspot" / "Offline", and the phone name.
 *
 * @property generation e.g. "4G", "3G"; only meaningful for [ConnectionKind.SIM].
 * @property bars 0..4 (providers clamp).
 * @property internet the active network has validated internet access.
 */
@Immutable
data class ConnectivityState(
    val kind: ConnectionKind = ConnectionKind.OFFLINE,
    val generation: String? = null,
    val bars: Int = 0,
    val phoneName: String? = null,
    val internet: Boolean = false,
)

interface ConnectivityProvider {
    val state: StateFlow<ConnectivityState>
}

enum class WeatherCondition {
    CLEAR,
    PARTLY_CLOUDY,
    CLOUDY,
    FOG,
    DRIZZLE,
    RAIN,
    SNOW,
    THUNDERSTORM,
    UNKNOWN,
}

/**
 * Weather from Open-Meteo by location, cached 30 min, offline-safe. The UI prefers the car's outside
 * temperature from CAN when available and uses [tempC] otherwise.
 *
 * @property label e.g. "Partly cloudy".
 * @property updatedAtWallMs wall-clock time of the fetch (System.currentTimeMillis base).
 * @property stale served from cache after a failed refresh.
 */
@Immutable
data class WeatherState(
    val tempC: Float?,
    val condition: WeatherCondition,
    val label: String,
    val isDay: Boolean = true,
    val updatedAtWallMs: Long,
    val stale: Boolean = false,
)

interface WeatherProvider {
    /** null until the first successful fetch (or cache read). */
    val state: StateFlow<WeatherState?>

    fun refresh()
}
