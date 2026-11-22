package app.clahome.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.knobPressPlaysMusic
import app.clahome.ui.overlay.overlayButtons

/**
 * Console-knob focus for the current page (REQUIREMENTS F4). The knob has two levels (owner decision 2026-11-21):
 * - tab level, nothing highlighted ([inPage] false): turn and slide up/down switch the rail tab (see [KnobTabs]);
 * - page level, after a push on Phone, Car, Apps or Settings ([enter]): the focus ring shows on the page's entry item
 *   (the first one, or e.g. Answer on a ringing call), turn = move the ring one item, slide up/down = one row (a grid's
 *   column count, 1 for lists), push = open the focused item, knob Back = back to tab level ([clear]).
 * Overlays use their own instance (with [initial] on Answer for a ringing call). The UI clears the ring (back to tab
 * level) on a touch, on any navigation (a new page gets a new focus) and after [KNOB_IDLE_CLEAR_MS] without the knob.
 * Thread confinement: main thread (composition and the UI's action collector).
 */
@Stable
class KnobFocus(initial: Int = -1) {
    var index by mutableIntStateOf(initial)
        private set
    private var count = 0
    private var columns = 1
    private var entry = 0
    private var enteredFor: Any? = null
    private var onActivate: (Int) -> Unit = {}

    /** The ring is showing: the knob is inside the page (page level). */
    val inPage: Boolean get() = index >= 0

    /**
     * A page declares [count] focusable items in display order, laid out in [columns] columns; [entry] is where the
     * ring appears when the knob enters the page. A non-null [enterFor] enters the page by itself, once per distinct
     * value (e.g. a ringing call on the Phone page, like the call card it replaces).
     */
    fun bind(count: Int, columns: Int = 1, entry: Int = 0, enterFor: Any? = null, onActivate: (Int) -> Unit) {
        this.count = count
        this.columns = columns.coerceAtLeast(1)
        this.entry = entry
        this.onActivate = onActivate
        if (index >= count) index = count - 1
        if (enterFor != enteredFor) {
            enteredFor = enterFor
            if (enterFor != null) enter()
        }
    }

    /** Enters the page: the ring appears on the entry item (nothing to focus: stays at tab level). */
    fun enter() {
        if (count > 0) index = entry.coerceIn(0, count - 1)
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

    /** Knob push: opens the focused item; with nothing focused yet it only enters the page ([enter]). */
    fun activate() {
        when {
            count == 0 -> Unit
            index !in 0 until count -> enter()
            else -> onActivate(index)
        }
    }

    fun isFocused(i: Int) = index == i

    /** Clears the highlight and leaves the page level (knob Back, a touch, idle). */
    fun clear() {
        index = -1
    }
}

internal val LocalKnobFocus = staticCompositionLocalOf { KnobFocus() }

/** The page's knob highlight goes away after this long without a knob turn (F4: no stale selection). */
internal const val KNOB_IDLE_CLEAR_MS = 8_000L

/**
 * A page declares its focusable actions in display order ([entry]: where the ring appears on entering the page;
 * [enterFor]: see [KnobFocus.bind]).
 */
@Composable
internal fun BindKnobFocus(count: Int, columns: Int = 1, entry: Int = 0, enterFor: Any? = null, onActivate: (Int) -> Unit) {
    val focus = LocalKnobFocus.current
    val latest by rememberUpdatedState(onActivate)
    SideEffect { focus.bind(count, columns, entry, enterFor) { latest(it) } }
}

/** Pages where the knob push enters the page (REQUIREMENTS F4): every page except Home and Media (push = play/pause). */
internal fun knobEntersPage(page: Page): Boolean = !knobPressPlaysMusic(page)

/**
 * Whether an overlay takes the knob from the page (turn and slide move its buttons, push presses, G1): the call card and
 * the warnings, which have buttons. A warning on Home or Media leaves the knob to the tabs and the music (it covers only
 * a strip of the screen; knob Back dismisses it; docs/REVIEW.md #20).
 */
internal fun overlayTakesKnob(overlay: OverlayEvent?, page: Page): Boolean =
    overlayButtons(overlay).isNotEmpty() && !(overlay is OverlayEvent.Warning && knobPressPlaysMusic(page))

/** A fast knob spin: detents closer together than this are coalesced into one tab change ([KnobTabs]). */
internal const val TAB_SPIN_COALESCE_MS = 200L

/**
 * Rail tab steps from the knob at tab level (owner decision 2026-11-21): one tab per detent or slide, down the rail
 * (Home, Media, Phone, Car, Apps) for clockwise/down, clamped at both ends (no wrap-around; a page off the rail counts
 * as its rail parent). A deliberate step shows at once. Steps that follow the previous one within [windowMs] (a fast
 * spin) keep counting but aren't shown: [flush], [windowMs] after the spin stops, shows the final tab, so a quick spin
 * lands on the right tab without flashing every page in between.
 * Thread confinement: the UI's action collector (main thread).
 */
internal class KnobTabs(val windowMs: Long = TAB_SPIN_COALESCE_MS) {
    /** The tab a fast spin is heading for, not shown yet. */
    private var pending: Page? = null

    /** The page our last navigation left on screen; anything else means a touch or other navigation came between. */
    private var shown: Page? = null
    private var lastStepAtMs: Long? = null

    /** A fast spin's tab is waiting for [flush]. */
    val spinning: Boolean get() = pending != null

    /** One step of [delta] tabs from [current] at [atMs]. Returns the page to show now, or null (coalesced, or at an end). */
    fun step(current: Page, delta: Int, atMs: Long): Page? {
        if (current != shown) {
            // A touch or another navigation came between: count from what is on screen, and show this step at once.
            pending = null
            lastStepAtMs = null
        }
        val base = pending ?: current
        val target = NavigatorImpl.railNeighbour(base, delta)
        val last = lastStepAtMs
        lastStepAtMs = atMs
        if (target == NavigatorImpl.railPageOf(base)) return null // at the end of the rail
        if (last != null && atMs - last in 0 until windowMs) {
            pending = target
            return null
        }
        pending = null
        shown = target
        return target
    }

    /** The end of a fast spin: the tab to show, unless nothing is pending or the page changed meanwhile. */
    fun flush(current: Page): Page? {
        val target = pending ?: return null
        pending = null
        if (current != shown) return null
        shown = target
        return target
    }
}
