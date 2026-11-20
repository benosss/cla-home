package app.clahome.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Steering-wheel and console-knob keys, named after the stock `EIdriverEnum` values seen on this car. */
enum class InputKey {
    TURN_LEFT,
    TURN_RIGHT,
    PRESS,
    LEFT,
    RIGHT,
    UP,
    DOWN,
    BACK,
    HOME,
    PICK_UP,
    HANG_UP,
    VOL_ADD,
    VOL_DES,
    MUTE,
    SPEECH,

    /** Any other `EIdriverEnum` value; the original name is kept in [InputEvent.raw]. */
    OTHER,
    ;

    companion object {
        fun fromLogName(name: String): InputKey =
            entries.firstOrNull { it != OTHER && it.name == name } ?: OTHER
    }
}

/** Stock `EBtnStateEnum`. */
enum class ButtonState {
    DOWN,
    UP,
    LONG_PRESS,
    UNKNOWN,
    ;

    companion object {
        fun fromLogName(name: String): ButtonState = when (name) {
            "BTN_DOWN" -> DOWN
            "BTN_UP" -> UP
            "BTN_LONG_PRESS" -> LONG_PRESS
            else -> UNKNOWN
        }
    }
}

/**
 * One raw key event from the car. [atMs] uses the [Clock] base; a fixture replay may use log timestamps
 * instead, so only differences between events of one source are meaningful.
 */
@Immutable
data class InputEvent(
    val key: InputKey,
    val btnState: ButtonState,
    val atMs: Long,
    val raw: String = key.name,
)

/** Raw car key events, decoded from the stock launcher's log. Hot; no replay. */
interface InputSource {
    val events: SharedFlow<InputEvent>
}

/** What a key means, after page- and call-aware mapping (docs/SPEC.md section 4). */
sealed interface UiAction {
    data object NextTrack : UiAction
    data object PrevTrack : UiAction
    data object PlayPause : UiAction
    data object FocusPrev : UiAction
    data object FocusNext : UiAction
    data object Activate : UiAction
    data object RailPrev : UiAction
    data object RailNext : UiAction
    data object ScrollUp : UiAction
    data object ScrollDown : UiAction
    data object Back : UiAction
    data object Home : UiAction

    /** Media transport actions are executed app-wide (even when Home isn't visible) by AppGraph. */
    val isMediaTransport: Boolean
        get() = this == NextTrack || this == PrevTrack || this == PlayPause
}

/** The context the router maps keys in. */
@Immutable
data class InputContext(
    val page: Page = Page.HOME,
    val callActive: Boolean = false,
    val homeVisible: Boolean = false,
    /**
     * The incoming/outgoing call card (with its buttons) is drawn over the music card. On Home the knob then drives
     * the card like on any other page (turn = move, push = press), not the hidden music transport (F4, G1).
     */
    val callCardShown: Boolean = false,
)

/**
 * Turns [InputEvent]s into [UiAction]s: knob turns skip tracks on Home (max one per 500 ms) and move focus
 * elsewhere; Answer/Hang-up mean next/previous track only when no call is active; and so on.
 *
 * The context hook is [context]: implementations derive it from [Navigator.page], [CallSource.state] and
 * [AppServices.homeVisible], and expose it for diagnostics and tests. [actions] is hot with no replay,
 * so actions are dropped when nobody listens.
 */
interface InputRouter {
    val actions: SharedFlow<UiAction>
    val context: StateFlow<InputContext>
}
