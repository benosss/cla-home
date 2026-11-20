package app.clahome.car

import app.clahome.core.AppServices
import app.clahome.core.ButtonState
import app.clahome.core.InputContext
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
import app.clahome.core.InputRouter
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
 * Button states follow what the stock launcher logs: knob turns arrive as BTN_DOWN (one per detent), every
 * other key once as BTN_UP on release; the volume keys log both. Long presses are ignored.
 */
class InputMapper(private val skipIntervalMs: Long = TRACK_SKIP_INTERVAL_MS) {

    private var lastSkipAtMs: Long? = null

    fun map(event: InputEvent, context: InputContext): UiAction? {
        val onHome = context.homeVisible && context.page == Page.HOME
        return when (event.key) {
            InputKey.TURN_LEFT, InputKey.TURN_RIGHT -> {
                if (event.btnState != ButtonState.DOWN || !context.homeVisible) return null
                val forward = event.key == InputKey.TURN_RIGHT
                if (onHome) skip(event.atMs, if (forward) UiAction.NextTrack else UiAction.PrevTrack)
                else if (forward) UiAction.FocusNext else UiAction.FocusPrev
            }
            // The wheel keys work app-wide (e.g. with Waze full screen); during a call the stock launcher owns them.
            InputKey.PICK_UP -> if (released(event) && !context.callActive) UiAction.NextTrack else null
            InputKey.HANG_UP -> if (released(event) && !context.callActive) UiAction.PrevTrack else null
            else -> {
                // Knob keys only mean something while our UI is in front; otherwise the stock launcher already
                // injected them as DPAD keys into the foreground app.
                if (!released(event) || !context.homeVisible) return null
                when (event.key) {
                    InputKey.PRESS -> if (onHome) UiAction.PlayPause else UiAction.Activate
                    InputKey.LEFT -> UiAction.RailPrev
                    InputKey.RIGHT -> UiAction.RailNext
                    InputKey.UP -> if (onHome) null else UiAction.ScrollUp
                    InputKey.DOWN -> if (onHome) null else UiAction.ScrollDown
                    InputKey.BACK -> UiAction.Back
                    InputKey.HOME -> UiAction.Home
                    else -> null // Volume and mute are the stock launcher's; SPEECH is unused.
                }
            }
        }
    }

    private fun released(event: InputEvent) = event.btnState == ButtonState.UP

    /** At most one track skip per [skipIntervalMs], however fast the knob spins. */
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

internal class InputRouterImpl(private val graph: AppServices) : InputRouter {

    private val _actions = MutableSharedFlow<UiAction>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val actions: SharedFlow<UiAction> = _actions.asSharedFlow()

    // Eagerly: the router needs the current page/call/visibility the moment a key arrives.
    override val context: StateFlow<InputContext> by lazy {
        combine(graph.navigator.page, graph.calls.state, graph.homeVisible) { page, call, visible ->
            InputContext(page = page, callActive = call.isActive, homeVisible = visible)
        }.stateIn(graph.env.scope, SharingStarted.Eagerly, InputContext())
    }

    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val mapper = InputMapper()
        graph.env.scope.launch {
            graph.input.events.collect { event ->
                mapper.map(event, context.value)?.let { _actions.tryEmit(it) }
            }
        }
    }
}
