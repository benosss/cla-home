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
import app.clahome.core.Clock
import app.clahome.core.DrivingState
import app.clahome.core.DrivingStateProvider
import app.clahome.core.SpeedSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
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
import kotlinx.coroutines.flow.transformLatest
import kotlin.math.roundToInt

/** Speed source selection and night, pure so it can be unit-tested. */
object DrivingRules {
    data class Input(val speedKmh: Int, val source: SpeedSource, val night: Boolean)

    /** CAN speed first, GPS only when the CAN box reports none. Night = low beam (owner decision). */
    fun input(car: CarState, gpsSpeedKmh: Int?): Input {
        val (speed, source) = when {
            car.speedKmh != null -> car.speedKmh to SpeedSource.CAN
            gpsSpeedKmh != null -> gpsSpeedKmh to SpeedSource.GPS
            else -> 0 to SpeedSource.NONE
        }
        return Input(speed, source, night = car.lights.low)
    }

    /** Stateless view (no hysteresis): moving = speed > 5 km/h. */
    fun of(car: CarState, gpsSpeedKmh: Int?): DrivingState {
        val i = input(car, gpsSpeedKmh)
        return DrivingState(i.speedKmh, i.speedKmh > DrivingState.MOVING_THRESHOLD_KMH, i.night, i.source)
    }
}

/**
 * The 5 km/h lockout with hysteresis, so stop-and-go traffic doesn't flip the UI: moving turns on above
 * [onAboveKmh] at once, and off only after the speed has stayed below [offBelowKmh] for [offHoldMs].
 * Not thread-safe.
 */
class MovingHysteresis(
    private val onAboveKmh: Int = DrivingState.MOVING_THRESHOLD_KMH,
    private val offBelowKmh: Int = OFF_BELOW_KMH,
    private val offHoldMs: Long = OFF_HOLD_MS,
) {
    var moving: Boolean = false
        private set
    private var slowSinceMs: Long? = null

    /** Feeds one speed sample. Returns when to call again to complete a pending "stopped", or null. */
    fun update(speedKmh: Int, nowMs: Long): Long? {
        when {
            speedKmh > onAboveKmh -> {
                moving = true
                slowSinceMs = null
            }
            !moving -> slowSinceMs = null
            speedKmh < offBelowKmh -> {
                val since = slowSinceMs ?: nowMs.also { slowSinceMs = it }
                if (nowMs - since >= offHoldMs) {
                    moving = false
                    slowSinceMs = null
                }
            }
            // Creeping between the thresholds while moving: still moving.
            else -> slowSinceMs = null
        }
        return slowSinceMs?.let { it + offHoldMs }
    }

    companion object {
        const val OFF_BELOW_KMH = 3
        const val OFF_HOLD_MS = 3_000L
    }
}

/** Applies [MovingHysteresis] to a stream of inputs, re-checking on time while a "stopped" is pending. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<DrivingRules.Input>.withHysteresis(clock: Clock): Flow<DrivingState> {
    val hysteresis = MovingHysteresis()
    return transformLatest { input ->
        var again = hysteresis.update(input.speedKmh, clock.nowMs())
        emit(DrivingState(input.speedKmh, hysteresis.moving, input.night, input.source))
        while (again != null) {
            delay((again - clock.nowMs()).coerceAtLeast(1L))
            again = hysteresis.update(input.speedKmh, clock.nowMs())
            emit(DrivingState(input.speedKmh, hysteresis.moving, input.night, input.source))
        }
    }.distinctUntilChanged()
}

/** CAN speed (0x01 / 0x36); GPS speed only while the CAN box reports none. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DrivingStateProviderImpl(graph: AppServices) : DrivingStateProvider {

    private val context = graph.env.context

    override val state: StateFlow<DrivingState> by lazy {
        val gps = graph.carData.state
            .map { it.speedKmh == null }
            .distinctUntilChanged()
            .flatMapLatest { needGps -> if (needGps) gpsSpeedKmh() else flowOf(null) }
        combine(graph.carData.state, gps, DrivingRules::input)
            .distinctUntilChanged()
            .withHysteresis(graph.env.clock)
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
