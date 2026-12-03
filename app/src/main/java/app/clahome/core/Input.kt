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

/**
 * What a key means, after page- and call-aware mapping (REQUIREMENTS F4). The knob actions are relative: the UI
 * decides by its knob level (owner decision 2026-11-21) whether a turn switches the rail tab or moves the focus ring.
 */
sealed interface UiAction {
    data object NextTrack : UiAction
    data object PrevTrack : UiAction
    data object PlayPause : UiAction

    /** Knob turn anticlockwise: previous tab up the rail, or (inside a page or on an overlay) the previous item. */
    data object FocusPrev : UiAction

    /** Knob turn clockwise: next tab down the rail, or (inside a page or on an overlay) the next item. */
    data object FocusNext : UiAction

    /** Knob push: enter the page (focus ring on its first item), or open the focused item. */
    data object Activate : UiAction

    /** Knob slide up: previous tab, or one row up inside a page. */
    data object ScrollUp : UiAction

    /** Knob slide down: next tab, or one row down inside a page. */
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
     * the card like on any other page (turn = move, push = press), not the hidden music transport (F4, G1); the UI
     * decides that from its own overlay state (the push is always [UiAction.Activate]).
     */
    val callCardShown: Boolean = false,
)

/**
 * Pages where the knob push plays/pauses the music (REQUIREMENTS F4, owner decision 2026-11-21: Home only since the
 * owner's decision 2026-11-24, "click on the knob and then rotate moves inside the media page"). On every other page,
 * Media included, the push enters the page (the knob focus ring appears) and then opens the focused item.
 */
fun knobPressPlaysMusic(page: Page): Boolean = page == Page.HOME

/**
 * Turns [InputEvent]s into [UiAction]s: knob turn and slide up/down = rail tab or focus (the UI's knob level), slide
 * left/right = previous/next track (max one per 500 ms), push = play/pause on Home and Media; Answer/Hang-up mean
 * next/previous track only when no call is active; and so on.
 *
 * The context hook is [context]: implementations derive it from [Navigator.page], [CallSource.state] and
 * [AppServices.homeVisible], and expose it for diagnostics and tests. [actions] is hot with no replay,
 * so actions are dropped when nobody listens.
 */
interface InputRouter {
    val actions: SharedFlow<UiAction>
    val context: StateFlow<InputContext>
}
