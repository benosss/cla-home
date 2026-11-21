package app.clahome.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the Apps page shows on the CarPlay tile (REQUIREMENTS B12). */
enum class CarPlayPhase {
    /** ZLink is on the unit (hidden or not) and nothing is happening: a tap starts it. */
    READY,

    /** After a tap: unhiding ZLink and waiting until it can be launched. */
    STARTING,

    /** ZLink reports an iPhone session (`CONNECTED`, wired or wireless). A tap brings it to the front. */
    CONNECTED,

    /** The last tap couldn't start CarPlay ([CarPlayState.failure] says why). Clears itself after a few seconds. */
    FAILED,

    /** ZLink (`com.zjinnova.zlink`) isn't on the unit at all. */
    MISSING,
}

/** Why a tap couldn't start CarPlay. */
enum class CarPlayFailure {
    /** The package manager refused to unhide ZLink (MANAGE_USERS not granted: whitelist not installed). */
    NOT_ALLOWED,

    /** ZLink was unhidden but its launcher activity didn't resolve in time. */
    DIDNT_APPEAR,

    /** Its activity resolved but couldn't be started. */
    LAUNCH_FAILED,
}

data class CarPlayState(val phase: CarPlayPhase = CarPlayPhase.READY, val failure: CarPlayFailure? = null)

/**
 * CarPlay on demand (REQUIREMENTS B12, owner decision 2026-11-21): ZLink stays hidden (`pm hide` state) so it can't
 * pop up full screen whenever the iPhone connects. A tap on the Apps tile unhides it, waits until its launcher
 * activity resolves and opens it; it is hidden again at standby and at boot unless a CarPlay session is connected.
 * Implemented in `system/carplay`.
 */
interface CarPlay {
    val state: StateFlow<CarPlayState>

    /** The user tapped CarPlay. Fire-and-forget from the main thread; a second tap while starting is ignored. */
    fun open()

    /**
     * True from a tap until standby or a failed start. ZLink coming to the front in that time was asked for, however
     * long the phone took to connect and however often a wireless session dropped and came back.
     */
    fun isUserSession(): Boolean = false

    /** Inert implementation for fakes and previews: always ready, never opens anything. */
    object None : CarPlay {
        private val ready = MutableStateFlow(CarPlayState()).asStateFlow()
        override val state: StateFlow<CarPlayState> = ready
        override fun open() = Unit
    }
}
