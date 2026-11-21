package app.clahome.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The controls in the Home quick-controls panel (tap the connection line on Home). */
enum class QuickToggleKind { WIFI, MOBILE_DATA, PHONE_BLUETOOTH }

/** What a tap on a control does. */
enum class QuickToggleAction {
    /** Switches it on or off right here. */
    SWITCH,

    /**
     * Opens the stock screen that owns it. The phone's Bluetooth runs on the head unit's separate Bluetooth module,
     * driven only by the stock launcher, which offers no command to switch it from outside: its phone screen does.
     */
    OPEN_STOCK_SCREEN,
}

/**
 * One control as the system reports it.
 *
 * @property on on or off right now; null when unknown. For [QuickToggleKind.PHONE_BLUETOOTH]: a phone is connected.
 * @property busy switching right now (Wi-Fi takes a second or two to turn on or off).
 * @property enabled false: the control is shown greyed out and [detail] says why (no SIM, airplane mode, ...).
 * @property detail one short line under the label: the state ("On", "Connected") or the reason it's unavailable.
 * @property lockedWhileMoving disabled only because the car is moving (it opens a full stock screen, A12).
 */
@Immutable
data class QuickToggleState(
    val kind: QuickToggleKind,
    val on: Boolean?,
    val busy: Boolean = false,
    val enabled: Boolean = true,
    val detail: String,
    val action: QuickToggleAction = QuickToggleAction.SWITCH,
    val lockedWhileMoving: Boolean = false,
)

@Immutable
data class QuickControlsState(
    val wifi: QuickToggleState,
    val mobileData: QuickToggleState,
    val phoneBluetooth: QuickToggleState,
) {
    /** In panel order. */
    val all: List<QuickToggleState> get() = listOf(wifi, mobileData, phoneBluetooth)

    companion object {
        /** Nothing can be controlled (fakes, previews, before the first read). */
        val Unavailable = QuickControlsState(
            wifi = QuickToggleState(QuickToggleKind.WIFI, on = null, enabled = false, detail = "Not available"),
            mobileData = QuickToggleState(QuickToggleKind.MOBILE_DATA, on = null, enabled = false, detail = "Not available"),
            phoneBluetooth = QuickToggleState(
                QuickToggleKind.PHONE_BLUETOOTH,
                on = null,
                enabled = false,
                detail = "Not available",
                action = QuickToggleAction.OPEN_STOCK_SCREEN,
            ),
        )
    }
}

/**
 * Wi-Fi, mobile data and the phone's Bluetooth from the Home screen, without opening Settings (implemented in
 * system/). Allowed while moving: each is one tap. The phone Bluetooth opens the stock phone screen instead (see
 * [QuickToggleAction.OPEN_STOCK_SCREEN]), so it follows that screen's lockout (A12).
 */
interface QuickToggles {
    /** Live while collected (the panel is open); reads the system state, no polling. */
    val state: StateFlow<QuickControlsState>

    /** Switches [kind] to the opposite of what [state] shows, or opens its stock screen. Fire-and-forget. */
    fun toggle(kind: QuickToggleKind)

    /** Inert implementation for fakes and previews. */
    object None : QuickToggles {
        private val unavailable = MutableStateFlow(QuickControlsState.Unavailable).asStateFlow()
        override val state: StateFlow<QuickControlsState> = unavailable
        override fun toggle(kind: QuickToggleKind) = Unit
    }
}
