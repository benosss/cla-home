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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlin.math.roundToInt

/** Speed source selection and night, pure so it can be unit-tested. */
object DrivingRules {
    /**
     * @property fresh false when no source has a current speed: [speedKmh] is then the last known one, and the
     *   lockout must keep its last state rather than unlock (fail closed, REQUIREMENTS A12/G1/H3).
     */
    data class Input(val speedKmh: Int, val source: SpeedSource, val night: Boolean, val fresh: Boolean = true)

    /**
     * Stateless pick (tests and the trivial case): CAN speed unless the car data is stale, then GPS, else nothing.
     * Night = low beam (owner decision). The provider uses [SpeedFusion], which adds GPS overriding a stuck CAN 0.
     */
    fun input(car: CarState, gpsSpeedKmh: Int?): Input {
        val can = car.speedKmh?.takeIf { !car.stale }
        return when {
            can != null -> Input(can, SpeedSource.CAN, night = car.lights.low)
            gpsSpeedKmh != null -> Input(gpsSpeedKmh, SpeedSource.GPS, night = car.lights.low)
            else -> Input(0, SpeedSource.NONE, night = car.lights.low, fresh = false)
        }
    }

    /** Stateless view (no hysteresis): moving = speed > 5 km/h. */
    fun of(car: CarState, gpsSpeedKmh: Int?): DrivingState {
        val i = input(car, gpsSpeedKmh)
        return DrivingState(i.speedKmh, i.speedKmh > DrivingState.MOVING_THRESHOLD_KMH, i.night, i.source)
    }
}

/**
 * Fuses CAN and GPS speed (REQUIREMENTS H3, SPEC section 7). CAN speed is used while it is fresh: not stale and a
 * frame within [canFreshMs]. GPS takes over when CAN has no fresh speed, and also when CAN keeps reading "stopped"
 * while GPS has reported more than [gpsOverrideKmh] for [gpsOverrideHoldMs] (every capture of this car is at
 * 0 km/h, so a CAN box that never fills the speed byte must not keep the lockouts off at 80 km/h). With neither
 * source fresh the result is not [DrivingRules.Input.fresh]: the last speed is kept and the hysteresis holds its
 * state. Not thread-safe; one caller.
 */
class SpeedFusion(
    private val canFreshMs: Long = CarLogPipeline.STALE_MS,
    private val gpsFreshMs: Long = GPS_FRESH_MS,
    private val gpsOverrideKmh: Int = GPS_OVERRIDE_KMH,
    private val gpsOverrideHoldMs: Long = GPS_OVERRIDE_HOLD_MS,
) {
    /** A GPS speed and the [app.clahome.core.Clock] time it arrived. */
    data class GpsSample(val kmh: Int, val atMs: Long)

    private var gpsFastSinceMs: Long? = null
    private var lastSpeed = 0

    /** Set the first time GPS overrode a CAN "stopped" (diagnostics). */
    var gpsOverrodeCan = false
        private set

    fun fuse(car: CarState, gps: GpsSample?, nowMs: Long): DrivingRules.Input {
        val night = car.lights.low
        val canSpeed = car.speedKmh
        val frameAt = car.lastFrameAtMs
        val canFresh = canSpeed != null && !car.stale && frameAt != null && nowMs - frameAt <= canFreshMs
        val gpsFresh = gps != null && nowMs - gps.atMs in 0..gpsFreshMs
        if (gpsFresh && gps!!.kmh > gpsOverrideKmh) {
            if (gpsFastSinceMs == null) gpsFastSinceMs = gps.atMs
        } else {
            gpsFastSinceMs = null
        }
        val gpsSustained = gpsFastSinceMs?.let { nowMs - it >= gpsOverrideHoldMs } == true
        val input = when {
            canFresh && !(canSpeed!! <= DrivingState.MOVING_THRESHOLD_KMH && gpsSustained) ->
                DrivingRules.Input(canSpeed, SpeedSource.CAN, night)
            gpsFresh -> {
                if (canFresh && !gpsOverrodeCan) {
                    gpsOverrodeCan = true
                    CarLog.w(TAG, "GPS speed overrides a CAN speed that keeps reading stopped (DEVICE-VERIFY 0x36)")
                }
                DrivingRules.Input(gps!!.kmh, SpeedSource.GPS, night)
            }
            else -> DrivingRules.Input(lastSpeed, SpeedSource.NONE, night, fresh = false)
        }
        if (input.fresh) lastSpeed = input.speedKmh
        return input
    }

    companion object {
        private const val TAG = "SpeedFusion"
        const val GPS_FRESH_MS = 3_000L
        const val GPS_OVERRIDE_KMH = 10
        const val GPS_OVERRIDE_HOLD_MS = 5_000L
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
        if (!input.fresh) {
            // No current speed from any source: never derive "stopped" from an old sample (fail closed).
            emit(DrivingState(input.speedKmh, hysteresis.moving, input.night, input.source))
            return@transformLatest
        }
        var again = hysteresis.update(input.speedKmh, clock.nowMs())
        emit(DrivingState(input.speedKmh, hysteresis.moving, input.night, input.source))
        while (again != null) {
            delay((again - clock.nowMs()).coerceAtLeast(1L))
            again = hysteresis.update(input.speedKmh, clock.nowMs())
            emit(DrivingState(input.speedKmh, hysteresis.moving, input.night, input.source))
        }
    }.distinctUntilChanged()
}

/**
 * Driving state from CAN speed (0x01 / 0x36) fused with GPS ([SpeedFusion]). GPS runs at 1 Hz whenever the unit is
 * awake (not in MCU standby) and somebody observes the state; freshness is re-checked every [TICK_MS], so a CAN
 * source that falls silent is noticed without waiting for the next frame.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DrivingStateProviderImpl(graph: AppServices) : DrivingStateProvider {

    private val context = graph.env.context
    private val clock = graph.env.clock

    override val state: StateFlow<DrivingState> by lazy {
        val gps = graph.stockEvents.status
            .map { it.standby }
            .distinctUntilChanged()
            .flatMapLatest { standby -> if (standby) flowOf(null) else gpsSamples() }
        val ticks = flow {
            while (true) {
                emit(Unit)
                delay(TICK_MS)
            }
        }
        val fusion = SpeedFusion()
        combine(graph.carData.state, gps, ticks) { car, sample, _ -> fusion.fuse(car, sample, clock.nowMs()) }
            .distinctUntilChanged()
            .withHysteresis(clock)
            .stateIn(graph.env.scope, SharingStarted.WhileSubscribed(5_000), DrivingState())
    }

    @SuppressLint("MissingPermission") // Checked right before requesting updates.
    private fun gpsSamples(): Flow<SpeedFusion.GpsSample?> = callbackFlow {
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
                trySend(if (location.hasSpeed()) SpeedFusion.GpsSample((location.speed * 3.6f).roundToInt(), clock.nowMs()) else null)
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
        const val TICK_MS = 2_000L
    }
}
