package app.clahome.system.carplay

import android.util.Log
import app.clahome.car.BootId
import app.clahome.core.CarPlay
import app.clahome.core.CarPlayFailure
import app.clahome.core.CarPlayPhase
import app.clahome.core.CarPlayState
import app.clahome.core.StockEvent
import app.clahome.core.StockEventSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/** Where a tap on the CarPlay tile is. */
internal enum class OpenPhase { IDLE, UNHIDING, LAUNCHING, OPEN, FAILED }

/** When ZLink may be hidden again. */
internal enum class RehideTrigger(val label: String) {
    /** The first process start in this boot (`/proc/sys/kernel/random/boot_id` changed). */
    BOOT("boot"),

    /** MCU standby (ACC off), live or rebuilt after the force-stop that follows it. */
    STANDBY("standby"),

    /** ACC on: the safety net for a hide at standby that failed or never ran. */
    WAKE("wake"),

    /** A session ended: in standby, or one the driver didn't start from the tile. */
    DISCONNECT("session ended"),
}

/**
 * Everything the rules look at. [hidden] null = not read yet or unreadable. [userSession]: the driver tapped the
 * CarPlay tile in this drive (until standby, or the tap failed).
 */
internal data class CarPlayModel(
    val installed: Boolean = true,
    val hidden: Boolean? = null,
    val connected: Boolean = false,
    val standby: Boolean = false,
    val userSession: Boolean = false,
    val phase: OpenPhase = OpenPhase.IDLE,
    val failure: CarPlayFailure? = null,
)

/** Pure rules of CarPlay on demand (REQUIREMENTS B12), unit-tested. */
internal object CarPlayRules {
    /** How long a tap waits for ZLink's launcher activity to resolve after unhiding it. */
    const val RESOLVE_TIMEOUT_MS = 5_000L
    const val RESOLVE_POLL_MS = 150L

    /** How long the tile says why the last tap failed. */
    const val FAILURE_SHOWN_MS = 6_000L

    /** After a process start in the same boot: how long to wait for the ACC state to be rebuilt. */
    const val RESTORE_WAIT_MS = 15_000L

    /** ZLink's status broadcast (`com.zjinnova.zlink`, extra `status`). */
    const val STATUS_CONNECTED = "CONNECTED"
    const val STATUS_DISCONNECT = "DISCONNECT"

    fun isStarting(m: CarPlayModel) = m.phase == OpenPhase.UNHIDING || m.phase == OpenPhase.LAUNCHING

    /**
     * CarPlay is there only in a drive in which the driver tapped its tile (owner, 2026-11-21, and again 2026-11-25:
     * "only when I manually press on CarPlay in the apps, otherwise only our home screen"). ZLink is hidden again when
     * it is on the unit, not known to be hidden already and no tap is starting it:
     * - at standby always, even with a session connected: switching the car off ends the drive, and a ZLink left
     *   visible for a connected session put CarPlay back on screen by itself at the next start;
     * - at boot, at wake and when a session ends, unless the driver started CarPlay in this drive (a wireless hiccup
     *   mid-drive keeps it). A session ending in standby always hides it.
     */
    fun shouldRehide(trigger: RehideTrigger, m: CarPlayModel): Boolean {
        if (!m.installed || m.hidden == true || isStarting(m)) return false
        return when (trigger) {
            RehideTrigger.STANDBY -> true
            RehideTrigger.BOOT, RehideTrigger.WAKE -> !m.userSession
            RehideTrigger.DISCONNECT -> m.standby || !m.userSession
        }
    }

    /** What the tile shows. */
    fun publicState(m: CarPlayModel): CarPlayState = when {
        !m.installed -> CarPlayState(CarPlayPhase.MISSING)
        isStarting(m) -> CarPlayState(CarPlayPhase.STARTING)
        m.phase == OpenPhase.FAILED -> CarPlayState(CarPlayPhase.FAILED, m.failure)
        m.connected -> CarPlayState(CarPlayPhase.CONNECTED)
        else -> CarPlayState(CarPlayPhase.READY)
    }

    /** ZLink's phone mode, logged only when it is one of its known fixed tokens. */
    fun connectionKind(phoneMode: String?): String = when (phoneMode) {
        "carplay_wired" -> "wired"
        "carplay_wireless" -> "wireless"
        else -> "other"
    }
}

/**
 * [CarPlay] on demand (REQUIREMENTS B12, owner decision 2026-11-21: "disable CarPlay on every start, I'll use it only
 * when I click on it"). ZLink (`com.zjinnova.zlink`) is a persistent system app that opens CarPlay full screen as soon
 * as the iPhone connects, and wireless CarPlay takes the unit off the home Wi-Fi; the stock firmware ships it hidden.
 *
 * - A tap: unhide ZLink, wait (at most [CarPlayRules.RESOLVE_TIMEOUT_MS]) until its launcher activity resolves, then
 *   open it through [launch] (SystemControls.openCarPlay, which records the tap so the open isn't sent back).
 * - Re-hidden at standby (live, or after the force-stop that follows ACC off) even with a session connected, and at
 *   boot, at wake and when a session ends unless the driver tapped the tile in this drive ([CarPlayRules.shouldRehide]).
 * - The session status comes from ZLink's broadcast, which any app can send (untrusted). The worst a spoofed status
 *   does is hide ZLink (its default state) or mark the tile CONNECTED.
 *
 * Every device change is reversible (`pm unhide com.zjinnova.zlink`); deploy/rollback.sh restores the state the
 * install backup recorded.
 */
internal class CarPlayController(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val main: CoroutineDispatcher,
    private val stockEvents: () -> StockEventSource,
    private val zlink: ZlinkPackage,
    private val store: CarPlayStore,
    private val launch: () -> Boolean,
    private val bootId: () -> String = { BootId.current },
) : CarPlay {

    private val lock = Mutex()
    private var model = CarPlayModel() // guarded by lock
    private val _state = MutableStateFlow(CarPlayState())
    override val state: StateFlow<CarPlayState> = _state.asStateFlow()

    private val started = AtomicBoolean(false)

    @Volatile private var userSession = false

    @Volatile private var liveAccSeen = false

    @Volatile private var liveStatusSeen = false
    private var openJob: Job? = null // guarded by this
    private var clearJob: Job? = null // guarded by this

    /** Called once per process (CarPlayModule.start, from AppGraph.start). */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        val events = stockEvents()
        // Subscribed before the start-up checks run, so no status is missed meanwhile.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { events.events.collect { onEvent(it) } }
        scope.launch(io) { onProcessStart(events) }
    }

    override fun isUserSession(): Boolean = userSession

    override fun open() {
        synchronized(this) {
            if (openJob?.isActive == true) return // a second tap while starting
            clearJob?.cancel()
            openJob = scope.launch(io) { runOpen() }
        }
    }

    // ---------------------------------------------------------------------------------------------------------

    private suspend fun onProcessStart(events: StockEventSource) {
        val boot = bootId()
        val saved = store.load(boot)
        val installed = zlink.isInstalled()
        val hidden = if (installed) zlink.isHidden() ?: !zlink.isLaunchable() else null
        update { copy(installed = installed, hidden = hidden, connected = if (liveStatusSeen) connected else saved == true) }
        if (saved == null) {
            // A new boot: nothing from the last one counts. ZLink must not be left visible from a session that was still
            // connected at the last standby.
            store.save(boot, false)
            rehide(RehideTrigger.BOOT)
            return
        }
        // Same boot, new process: usually the force-stop right after ACC off. Re-hide if that standby didn't get to.
        val status = withTimeoutOrNull(CarPlayRules.RESTORE_WAIT_MS) { events.status.first { it.restored } } ?: events.status.value
        if (!liveAccSeen) update { copy(standby = status.standby) }
        if (status.standby) rehide(RehideTrigger.STANDBY)
    }

    private suspend fun onEvent(e: StockEvent) {
        when (e) {
            StockEvent.Standby -> {
                liveAccSeen = true
                // A tap still starting is dropped: the car is switching off.
                synchronized(this) { openJob }?.cancelAndJoin()
                userSession = false
                update { copy(standby = true, userSession = false, phase = OpenPhase.IDLE, failure = null) }
                rehide(RehideTrigger.STANDBY)
            }
            StockEvent.Wake -> {
                liveAccSeen = true
                update { copy(standby = false) }
                rehide(RehideTrigger.WAKE)
            }
            is StockEvent.Zlink -> when (e.status) {
                CarPlayRules.STATUS_CONNECTED -> setConnected(true, e.phoneMode)
                CarPlayRules.STATUS_DISCONNECT -> {
                    setConnected(false, e.phoneMode)
                    rehide(RehideTrigger.DISCONNECT)
                }
                else -> Unit
            }
            is StockEvent.MediaRestore -> Unit
        }
    }

    private suspend fun setConnected(connected: Boolean, phoneMode: String?) {
        liveStatusSeen = true
        var changed = false
        update {
            changed = this.connected != connected
            copy(connected = connected)
        }
        if (!changed) return
        Log.i(TAG, if (connected) "CarPlay session connected (${CarPlayRules.connectionKind(phoneMode)})" else "CarPlay session ended")
        withContext(io) { store.save(bootId(), connected) }
    }

    private suspend fun rehide(trigger: RehideTrigger) = withContext(io) {
        lock.withLock {
            if (!CarPlayRules.shouldRehide(trigger, model)) return@withLock
            if (zlink.setHidden(true)) {
                model = model.copy(hidden = true, phase = if (model.phase == OpenPhase.OPEN) OpenPhase.IDLE else model.phase)
                Log.i(TAG, "ZLink hidden again (${trigger.label})")
            } else {
                Log.w(TAG, "Couldn't hide ZLink again (${trigger.label})")
            }
            publish()
        }
    }

    private suspend fun runOpen() {
        userSession = true
        if (!zlink.isInstalled()) {
            userSession = false
            update { copy(installed = false, phase = OpenPhase.IDLE, failure = null) }
            Log.w(TAG, "CarPlay tapped but ZLink isn't installed")
            return
        }
        update { copy(installed = true, userSession = true, phase = OpenPhase.UNHIDING, failure = null) }
        val hidden = zlink.isHidden() ?: !zlink.isLaunchable()
        if (hidden) {
            if (!zlink.setHidden(false)) return fail(CarPlayFailure.NOT_ALLOWED)
            Log.i(TAG, "ZLink unhidden for CarPlay")
        }
        update { copy(hidden = false, phase = OpenPhase.LAUNCHING) }
        val resolved = withTimeoutOrNull(CarPlayRules.RESOLVE_TIMEOUT_MS) {
            while (!zlink.isLaunchable()) delay(CarPlayRules.RESOLVE_POLL_MS)
            true
        } == true
        if (!resolved) return fail(CarPlayFailure.DIDNT_APPEAR)
        if (!withContext(main) { launch() }) return fail(CarPlayFailure.LAUNCH_FAILED)
        update { copy(phase = OpenPhase.OPEN) }
        Log.i(TAG, "CarPlay opened")
    }

    private suspend fun fail(reason: CarPlayFailure) {
        userSession = false
        update { copy(userSession = false, phase = OpenPhase.FAILED, failure = reason) }
        Log.w(TAG, "CarPlay didn't start: $reason")
        synchronized(this) {
            clearJob?.cancel()
            clearJob = scope.launch {
                delay(CarPlayRules.FAILURE_SHOWN_MS)
                update { if (phase == OpenPhase.FAILED) copy(phase = OpenPhase.IDLE, failure = null) else this }
            }
        }
    }

    private suspend inline fun update(crossinline f: CarPlayModel.() -> CarPlayModel) = lock.withLock {
        model = model.f()
        publish()
    }

    /** Call with [lock] held. */
    private fun publish() {
        _state.value = CarPlayRules.publicState(model)
    }

    private companion object {
        const val TAG = "CarPlay"
    }
}
