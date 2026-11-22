package app.clahome.car

import app.clahome.core.AppServices
import app.clahome.core.ButtonState
import app.clahome.core.CallState
import app.clahome.core.Gear
import app.clahome.core.InputContext
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
import app.clahome.core.InputRouter
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.UiAction
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Page- and call-aware key mapping (docs/SPEC.md section 4). Pure and single-threaded: the router feeds it
 * events in order.
 *
 * Button states follow what the stock launcher logs (its `handleKey` logs a key only when it acts on it):
 * knob turns arrive as BTN_DOWN (one per detent), every other key once as BTN_UP on release; the volume keys
 * log both. Long presses are never logged. The stock launcher also injects the knob keys as DPAD/BACK/HOME
 * KeyEvents into the foreground app; those duplicates are swallowed by the HomeActivity delegate, so each
 * physical action is handled once, from the log, where turn and slide are distinct.
 */
class InputMapper(private val skipIntervalMs: Long = TRACK_SKIP_INTERVAL_MS) {

    private var lastSkipAtMs: Long? = null

    /*
     * Owner decision 2026-11-21 (REQUIREMENTS F4): turn and slide up/down walk the rail tabs (or, once the push has
     * entered a page, its items: the UI keeps that level), slide left/right skip tracks on every page, push plays/pauses
     * on Home and Media and enters/opens elsewhere (decided by the UI's handleKnob: the push is always Activate).
     */
    fun map(event: InputEvent, context: InputContext): UiAction? {
        return when (event.key) {
            // The wheel keys work app-wide (e.g. with Waze full screen). With a call ringing or active the
            // stock launcher answers / hangs up on them, so they mean nothing else (no double handling).
            InputKey.PICK_UP -> if (released(event) && !context.callActive) UiAction.NextTrack else null
            InputKey.HANG_UP -> if (released(event) && !context.callActive) UiAction.PrevTrack else null
            // Knob keys only mean something while our UI is in front; otherwise the stock launcher already
            // injected them as DPAD keys into the foreground app.
            else -> if (!context.homeVisible) null else knob(event, context)
        }
    }

    private fun knob(event: InputEvent, context: InputContext): UiAction? = when (event.key) {
        // One BTN_DOWN per detent, no throttle: the UI coalesces a fast spin into one tab change.
        InputKey.TURN_RIGHT -> if (event.btnState == ButtonState.DOWN) UiAction.FocusNext else null
        InputKey.TURN_LEFT -> if (event.btnState == ButtonState.DOWN) UiAction.FocusPrev else null
        else -> if (!released(event)) {
            null
        } else {
            when (event.key) {
                // Always Activate: the UI decides what the push does (play/pause on Home and Media, the call card's
                // button while it is up, enter/open elsewhere), after committing a fast knob spin (KnobTabs), so a
                // push never acts on a page the spin was only passing through.
                InputKey.PRESS -> UiAction.Activate
                // During a call the stock launcher owns the call; a slide must not skip the music under it.
                InputKey.LEFT -> if (context.callActive) null else skip(event.atMs, UiAction.PrevTrack)
                InputKey.RIGHT -> if (context.callActive) null else skip(event.atMs, UiAction.NextTrack)
                InputKey.UP -> UiAction.ScrollUp
                InputKey.DOWN -> UiAction.ScrollDown
                InputKey.BACK -> UiAction.Back
                InputKey.HOME -> UiAction.Home
                else -> null // Volume and mute are the stock launcher's; SPEECH is unused (owner decision).
            }
        }
    }

    private fun released(event: InputEvent) = event.btnState == ButtonState.UP

    /** At most one track skip per [skipIntervalMs], however fast the knob is slid. */
    private fun skip(atMs: Long, action: UiAction): UiAction? {
        val last = lastSkipAtMs
        if (last != null && atMs - last in 0 until skipIntervalMs) return null
        lastSkipAtMs = atMs
        return action
    }

    companion object {
        const val TRACK_SKIP_INTERVAL_MS = 500L
    }
}

/** Side effects a key can have besides a [UiAction]. */
internal enum class KeyEffect { WAKE_SCREEN, CLOSE_CAMERA, ANSWER_CALL, HANG_UP_CALL, SHOW_OUR_HOME }

/** Everything [KeyPolicy] decides on, read at the moment the key arrives. */
internal data class KeyContext(
    val input: InputContext,
    val call: CallState = CallState.Idle,
    /** We switched the screen off with `main_close_screen`. */
    val screenOff: Boolean = false,
    /** A 360° view we opened (not the reverse camera) is on screen. */
    val cameraViewOpen: Boolean = false,
    val reverseGear: Boolean = false,
    /** Reverse camera or the original Audio 20 screen covers Android (hardware layers). */
    val androidCovered: Boolean = false,
)

internal data class KeyOutcome(val action: UiAction? = null, val effect: KeyEffect? = null)

/**
 * The router's decisions on top of [InputMapper], for the states the stock launcher leaves to us:
 * - Screen switched off by us: the stock OS never wakes it, so any car key wakes it (and does nothing else).
 * - A 360° view we opened: knob BACK / star close it (never while in reverse gear: that's the real camera).
 * - Reverse or the original screen up: the stock launcher drops every key (its `handleKey` returns while
 *   `iIsInReversing || !iIsInAndroid`), including Answer / Hang up. So during a call we answer / hang up
 *   ourselves ("the wheel buttons work even in reverse"), and every knob key is ignored: the page under the layer
 *   stays exactly where it was (G4), and on the original screen the knob drives the Mercedes menus (a slide there
 *   must not also skip our track). The wheel's track keys keep working.
 * - Knob star while a stock screen (phone, settings) is in front: the stock launcher handles HOME itself
 *   there, so bring our HOME back to the front.
 */
internal class KeyPolicy(private val mapper: InputMapper = InputMapper()) {

    fun handle(event: InputEvent, ctx: KeyContext): KeyOutcome {
        val released = event.btnState == ButtonState.UP
        val pressedOrTurned = event.btnState == ButtonState.UP || event.btnState == ButtonState.DOWN
        if (ctx.screenOff) return if (pressedOrTurned) KeyOutcome(effect = KeyEffect.WAKE_SCREEN) else KeyOutcome()

        if (ctx.cameraViewOpen && !ctx.reverseGear && released && (event.key == InputKey.BACK || event.key == InputKey.HOME)) {
            return KeyOutcome(effect = KeyEffect.CLOSE_CAMERA)
        }

        val covered = ctx.androidCovered || (ctx.cameraViewOpen && !ctx.reverseGear)
        if (covered && released) {
            when {
                event.key == InputKey.PICK_UP && ctx.call is CallState.Ringing -> return KeyOutcome(effect = KeyEffect.ANSWER_CALL)
                event.key == InputKey.HANG_UP && ctx.call.isActive -> return KeyOutcome(effect = KeyEffect.HANG_UP_CALL)
            }
        }

        if (!covered && released && event.key == InputKey.HOME && !ctx.input.homeVisible) {
            return KeyOutcome(effect = KeyEffect.SHOW_OUR_HOME)
        }

        val action = mapper.map(event, ctx.input) ?: return KeyOutcome()
        // Under a hardware layer only the wheel's (audible) track keys act; the UI underneath stays put.
        val wheelKey = event.key == InputKey.PICK_UP || event.key == InputKey.HANG_UP
        return if (covered && !(wheelKey && action.isMediaTransport)) KeyOutcome() else KeyOutcome(action = action)
    }
}

/**
 * The full call card (ringing or dialing) is on screen: the Phone page shows the call itself instead, and an active
 * call collapses to a compact, non-modal banner without knob-focusable buttons (the wheel hangs up).
 */
internal fun callCardShown(overlay: OverlayEvent?, page: Page): Boolean =
    overlay is OverlayEvent.Call && overlay.call !is CallState.Active && page != Page.PHONE

internal class InputRouterImpl(private val graph: AppServices) : InputRouter {

    private val _actions = MutableSharedFlow<UiAction>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val actions: SharedFlow<UiAction> = _actions.asSharedFlow()

    // For diagnostics and tests; the router itself reads the sources directly when a key arrives.
    override val context: StateFlow<InputContext> by lazy {
        combine(graph.navigator.page, graph.calls.state, graph.homeVisible, graph.overlays.visible) { page, call, visible, overlay ->
            InputContext(page = page, callActive = call.isActive, homeVisible = visible, callCardShown = callCardShown(overlay, page))
        }.stateIn(graph.env.scope, SharingStarted.Eagerly, InputContext())
    }

    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val policy = KeyPolicy()
        graph.env.scope.launch {
            graph.input.events.collect { event ->
                val outcome = policy.handle(event, currentContext())
                outcome.effect?.let(::apply)
                outcome.action?.let { _actions.tryEmit(it) }
            }
        }
    }

    private fun currentContext(): KeyContext {
        val call = graph.calls.state.value
        val car = graph.carData.state.value
        val stock = graph.stockLauncher as? StockControl
        val page = graph.navigator.page.value
        return KeyContext(
            input = InputContext(
                page = page,
                callActive = call.isActive,
                homeVisible = graph.homeVisible.value,
                callCardShown = callCardShown(graph.overlays.visible.value, page),
            ),
            call = call,
            screenOff = stock?.screenOff?.value ?: false,
            cameraViewOpen = stock?.cameraViewOpen ?: false,
            reverseGear = car.gear == Gear.R,
            androidCovered = car.reverseActive || car.originalScreenActive,
        )
    }

    private fun apply(effect: KeyEffect) {
        val stock = graph.stockLauncher as? StockControl
        when (effect) {
            KeyEffect.WAKE_SCREEN -> stock?.wakeScreen()
            KeyEffect.CLOSE_CAMERA -> graph.stockLauncher.close360()
            KeyEffect.ANSWER_CALL -> graph.calls.answer()
            KeyEffect.HANG_UP_CALL -> graph.calls.hangUp()
            KeyEffect.SHOW_OUR_HOME -> stock?.showOurHome()
        }
    }
}
