package app.clahome.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
    private var enterWhenBound = false
    private var onActivate: (Int) -> Unit = {}
    private var onBack: (() -> Boolean)? = null

    /** The ring is showing: the knob is inside the page (page level). */
    val inPage: Boolean get() = index >= 0

    /**
     * The page keeps the knob at page level even with no ring showing (the Media page's open playlist: a list on its
     * own). A turn brings the ring back on the entry item, a push opens it there (an unfocused push enters first).
     */
    var holdsKnob: Boolean = false
        private set

    /**
     * A page declares [count] focusable items in display order, laid out in [columns] columns; [entry] is where the
     * ring appears when the knob enters the page. A non-null [enterFor] enters the page by itself, once per distinct
     * value (e.g. a ringing call on the Phone page, like the call card it replaces).
     */
    fun bind(
        count: Int,
        columns: Int = 1,
        entry: Int = 0,
        enterFor: Any? = null,
        holdsKnob: Boolean = false,
        onBack: (() -> Boolean)? = null,
        onActivate: (Int) -> Unit,
    ) {
        this.count = count
        this.columns = columns.coerceAtLeast(1)
        this.entry = entry
        this.holdsKnob = holdsKnob
        this.onBack = onBack
        this.onActivate = onActivate
        if (index >= count) index = count - 1
        if (enterFor != enteredFor) {
            enteredFor = enterFor
            if (enterFor != null) enter()
        }
        if (enterWhenBound && count > 0) {
            enterWhenBound = false
            enter()
        }
    }

    /**
     * Enters the page as soon as it declares its items: a knob push that arrived while a fast spin was still heading
     * for this page, before the page was composed ([KnobTabs.takeEnter]).
     */
    fun enterOnBind() {
        if (count > 0) enter() else enterWhenBound = true
    }

    /** Enters the page: the ring appears on the entry item (nothing to focus: stays at tab level). */
    fun enter() {
        if (count > 0) index = entry.coerceIn(0, count - 1)
    }

    /** Knob turn: next/previous item, clamped at the ends; with no ring yet, the ring appears on the entry item. */
    fun move(delta: Int) {
        if (count == 0) return
        index = if (index < 0) entry.coerceIn(0, count - 1) else (index + delta).coerceIn(0, count - 1)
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

    /** Knob Back for the page itself first (e.g. closing the Media page's playlist); true when the page handled it. */
    fun back(): Boolean = onBack?.invoke() == true

    /** Clears the highlight and leaves the page level (knob Back, a touch, idle). */
    fun clear() {
        index = -1
        enterWhenBound = false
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
internal fun BindKnobFocus(
    count: Int,
    columns: Int = 1,
    entry: Int = 0,
    enterFor: Any? = null,
    holdsKnob: Boolean = false,
    onBack: (() -> Boolean)? = null,
    onActivate: (Int) -> Unit,
) {
    val focus = LocalKnobFocus.current
    val latest by rememberUpdatedState(onActivate)
    val back by rememberUpdatedState(onBack)
    SideEffect { focus.bind(count, columns, entry, enterFor, holdsKnob, back?.let { { back?.invoke() == true } }) { latest(it) } }
}

/** Pages where the knob push enters the page (REQUIREMENTS F4): every page except Home and Media (push = play/pause). */
internal fun knobEntersPage(page: Page): Boolean = !knobPressPlaysMusic(page)

/**
 * Whether an overlay takes the knob from the page (turn and slide move its buttons, push presses, G1): the call card and
 * the warnings, which have buttons. A warning on Home or Media leaves the knob to the tabs and the music (it covers only
 * a strip of the screen; knob Back dismisses it; docs/REVIEW.md #20).
 */
internal fun overlayTakesKnob(overlay: OverlayEvent?, page: Page): Boolean =
    overlayButtons(overlay).isNotEmpty() && !(overlay is OverlayEvent.Warning && (page == Page.HOME || page == Page.MEDIA))

/** A fast knob spin: detents closer together than this are coalesced into one tab change ([KnobTabs]). */
internal const val TAB_SPIN_COALESCE_MS = 200L

/**
 * Rail tab steps from the knob at tab level (owner decision 2026-11-21): one tab per detent or slide, down the rail
 * (Home, Media, Phone, Car, Apps) for clockwise/down, clamped at both ends (no wrap-around; a page off the rail counts
 * as its rail parent). A deliberate step shows at once. Steps that follow the previous one within [windowMs] (a fast
 * spin) keep counting but the page doesn't change yet: [flush], [windowMs] after the spin stops, shows the final tab,
 * so a quick spin lands on the right tab without flashing every page in between. Meanwhile [pending] is observable:
 * the rail's pill follows every detent (docs/MOTION.md: motion never delays information or input).
 * A knob push during a spin commits it first ([flush], then the push acts on that page; [takeEnter]); Back, Home and
 * a lifecycle stop drop it ([cancel]).
 * Thread confinement: the UI's action collector and composition (main thread).
 */
@Stable
internal class KnobTabs(val windowMs: Long = TAB_SPIN_COALESCE_MS) {
    /** The tab a fast spin is heading for, not shown as a page yet (the rail's pill already shows it). */
    var pending by mutableStateOf<Page?>(null)
        private set

    /** The page our last navigation left on screen; anything else means a touch or other navigation came between. */
    private var shown: Page? = null
    private var lastStepAtMs: Long? = null

    /** A page a knob push asked to enter while the spin heading for it was being committed. */
    private var enterOnArrival: Page? = null

    /** A fast spin's tab is waiting for [flush]. */
    val spinning: Boolean get() = pending != null

    /** One step of [delta] tabs from [current] at [atMs]. Returns the page to show now, or null (coalesced, or at an end). */
    fun step(current: Page, delta: Int, atMs: Long): Page? {
        val last = lastStepAtMs
        if (current != shown || (last != null && atMs - last !in 0 until STALE_FACTOR * windowMs)) {
            // A touch or another navigation came between, or a spin was never flushed (its flush died with a
            // lifecycle stop): count from what is on screen, and show this step at once.
            pending = null
            lastStepAtMs = null
        }
        val base = pending ?: current
        val target = NavigatorImpl.railNeighbour(base, delta)
        val previous = lastStepAtMs
        lastStepAtMs = atMs
        if (target == NavigatorImpl.railPageOf(base)) return null // at the end of the rail
        if (previous != null && atMs - previous in 0 until windowMs) {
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

    /** Drops a spin that hasn't been shown (Back, Home, the activity stopping). */
    fun cancel() {
        pending = null
        lastStepAtMs = null
    }

    /** The next page composed as [page] should enter its page level at once (a push that committed a spin). */
    fun enterOnArrival(page: Page) {
        enterOnArrival = page
    }

    /** True once if [page] was asked to enter its page level when it arrives ([enterOnArrival]). */
    fun takeEnter(page: Page): Boolean {
        if (enterOnArrival != page) return false
        enterOnArrival = null
        return true
    }

    private companion object {
        /** A pending spin older than this many windows was never flushed. */
        const val STALE_FACTOR = 2
    }
}
