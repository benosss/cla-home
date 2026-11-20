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
 * Console-knob focus for the current page: turn = move, press = activate, slide up/down = move too
 * (lists are at most 6 rows). Nothing is highlighted until the knob is first used.
 */
@Stable
class KnobFocus {
    var index by mutableIntStateOf(-1)
        private set
    private var count = 0
    private var onActivate: (Int) -> Unit = {}

    fun bind(count: Int, onActivate: (Int) -> Unit) {
        this.count = count
        this.onActivate = onActivate
        if (index >= count) index = count - 1
    }

    fun move(delta: Int) {
        if (count == 0) return
        index = if (index < 0) 0 else (index + delta).coerceIn(0, count - 1)
    }

    fun activate() {
        if (index in 0 until count) onActivate(index)
    }

    fun isFocused(i: Int) = index == i
}

internal val LocalKnobFocus = staticCompositionLocalOf { KnobFocus() }

/** A page declares its focusable actions in display order. */
@Composable
internal fun BindKnobFocus(count: Int, onActivate: (Int) -> Unit) {
    val focus = LocalKnobFocus.current
    val latest by rememberUpdatedState(onActivate)
    SideEffect { focus.bind(count) { latest(it) } }
}
