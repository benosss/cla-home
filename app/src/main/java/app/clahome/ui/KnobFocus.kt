package app.clahome.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Console-knob focus for the current page (REQUIREMENTS F4, other pages): turn = move the selection one
 * item, slide up/down = move one row (a grid's column count, 1 for lists), push = open. Nothing is
 * highlighted until the knob is first used (unless [initial] says where to start, e.g. Answer on a ringing call);
 * with nothing highlighted, the first push only shows where the focus is. The UI clears the highlight on a touch and
 * after a few seconds without the knob ([KNOB_IDLE_CLEAR_MS]).
 * Thread confinement: main thread (composition and the UI's action collector).
 */
@Stable
class KnobFocus(initial: Int = -1) {
    var index by mutableIntStateOf(initial)
        private set
    private var count = 0
    private var columns = 1
    private var onActivate: (Int) -> Unit = {}

    /** A page declares [count] focusable items in display order, laid out in [columns] columns. */
    fun bind(count: Int, columns: Int = 1, onActivate: (Int) -> Unit) {
        this.count = count
        this.columns = columns.coerceAtLeast(1)
        this.onActivate = onActivate
        if (index >= count) index = count - 1
    }

    /** Knob turn: next/previous item, clamped at the ends. */
    fun move(delta: Int) {
        if (count == 0) return
        index = if (index < 0) 0 else (index + delta).coerceIn(0, count - 1)
    }

    /** Knob slide up/down: one row up or down, staying in the same column when it can. */
    fun moveRow(delta: Int) {
        if (count == 0) return
        if (index < 0) {
            index = 0
            return
        }
        val target = index + delta * columns
        index = when {
            target < 0 -> index % columns
            target >= count -> {
                // Last row may be short: go to the last item if there is a row below, else stay.
                val lastRowStart = (count - 1) / columns * columns
                if (index < lastRowStart) count - 1 else index
            }
            else -> target
        }
    }

    /** Knob push: opens the focused item; with nothing focused yet it only shows the focus. */
    fun activate() {
        when {
            count == 0 -> Unit
            index !in 0 until count -> index = 0
            else -> onActivate(index)
        }
    }

    fun isFocused(i: Int) = index == i

    /** Clears the highlight (e.g. after a touch). */
    fun clear() {
        index = -1
    }
}

internal val LocalKnobFocus = staticCompositionLocalOf { KnobFocus() }

/** The page's knob highlight goes away after this long without a knob turn (F4: no stale selection). */
internal const val KNOB_IDLE_CLEAR_MS = 8_000L

/** A page declares its focusable actions in display order. */
@Composable
internal fun BindKnobFocus(count: Int, columns: Int = 1, onActivate: (Int) -> Unit) {
    val focus = LocalKnobFocus.current
    val latest by rememberUpdatedState(onActivate)
    SideEffect { focus.bind(count, columns) { latest(it) } }
}
