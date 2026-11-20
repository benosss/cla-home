package app.clahome.car

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import app.clahome.core.AppServices
import app.clahome.core.CarState
import app.clahome.core.DrivingState
import app.clahome.core.DrivingStateProvider
import app.clahome.core.SpeedSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlin.math.roundToInt

/** moving / night from car data; pure so it can be unit-tested. */
object DrivingRules {
    fun of(car: CarState, gpsSpeedKmh: Int?): DrivingState {
        val (speed, source) = when {
            car.speedKmh != null -> car.speedKmh to SpeedSource.CAN
            gpsSpeedKmh != null -> gpsSpeedKmh to SpeedSource.GPS
            else -> 0 to SpeedSource.NONE
        }
        return DrivingState(
            speedKmh = speed,
            moving = speed > DrivingState.MOVING_THRESHOLD_KMH,
            night = car.lights.low,
            speedSource = source,
        )
    }
}

/** CAN speed (0x35/0x36/0x01); GPS speed only while the CAN box reports none. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DrivingStateProviderImpl(graph: AppServices) : DrivingStateProvider {

    private val context = graph.env.context

    override val state: StateFlow<DrivingState> by lazy {
        val gps = graph.carData.state
            .map { it.speedKmh == null }
            .distinctUntilChanged()
            .flatMapLatest { needGps -> if (needGps) gpsSpeedKmh() else flowOf(null) }
        combine(graph.carData.state, gps) { car, gpsSpeed -> DrivingRules.of(car, gpsSpeed) }
            .distinctUntilChanged()
            .stateIn(graph.env.scope, SharingStarted.WhileSubscribed(5_000), DrivingState())
    }

    @SuppressLint("MissingPermission") // Checked right before requesting updates.
    private fun gpsSpeedKmh(): Flow<Int?> = callbackFlow {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (lm == null || !granted || !lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            trySend(null)
            awaitClose()
            return@callbackFlow
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                trySend(if (location.hasSpeed()) (location.speed * 3.6f).roundToInt() else null)
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) {
                trySend(null)
            }
        }
        trySend(null)
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, GPS_INTERVAL_MS, 0f, listener, Looper.getMainLooper())
        awaitClose { lm.removeUpdates(listener) }
    }

    private companion object {
        const val GPS_INTERVAL_MS = 1_000L
    }
}
