package app.clahome.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Overlay priority, highest first (docs/SPEC.md section 7). Reverse is above all of these but is a
 * hardware layer, so it shows up here only as suppression.
 *
 * @property latestWins within this priority the most recently updated event is shown (feedback);
 *   otherwise first come, first shown.
 */
enum class OverlayPriority(val rank: Int, val latestWins: Boolean) {
    SAFETY_ALERT(4, latestWins = false),
    CALL(3, latestWins = false),
    WARNING(2, latestWins = false),
    FEEDBACK(1, latestWins = true),
}

enum class SafetyIssue {
    DOOR_FRONT_LEFT,
    DOOR_FRONT_RIGHT,
    DOOR_REAR_LEFT,
    DOOR_REAR_RIGHT,
    BOOT,
    BONNET,
    SEATBELT,
    HANDBRAKE,
}

enum class WarningKind { LOW_TYRE, LIGHTS_ON_PARKED, OTHER }

/**
 * Something to show on top of the current page. Posting an event with the same [key] again updates it
 * in place (and restarts its timeout).
 */
sealed interface OverlayEvent {
    val key: String
    val priority: OverlayPriority

    /** Auto-hide this long after the last post; null = until resolved. */
    val timeoutMs: Long? get() = null

    /** The user may close it (the ✕ on warnings). */
    val dismissible: Boolean get() = false

    /** Dark red banner while moving with a door/boot/bonnet open, belt off or handbrake on. Until resolved. */
    @Immutable
    data class SafetyAlert(val issues: List<SafetyIssue>, val speedKmh: Int) : OverlayEvent {
        override val key: String get() = KEY
        override val priority: OverlayPriority get() = OverlayPriority.SAFETY_ALERT

        companion object {
            const val KEY = "safety"
        }
    }

    /** Incoming / outgoing / active call card. Post with a non-idle state; resolve [KEY] when idle. */
    @Immutable
    data class Call(val call: CallState) : OverlayEvent {
        override val key: String get() = KEY
        override val priority: OverlayPriority get() = OverlayPriority.CALL

        companion object {
            const val KEY = "call"
        }
    }

    /**
     * Amber, dismissible. [id] identifies the condition (e.g. "tyre"): once dismissed, posts with the
     * same id are ignored until the producer calls [OverlayQueue.resolve] for its key.
     */
    @Immutable
    data class Warning(
        val id: String,
        val kind: WarningKind,
        val title: String,
        val detail: String? = null,
    ) : OverlayEvent {
        override val key: String get() = keyFor(id)
        override val priority: OverlayPriority get() = OverlayPriority.WARNING
        override val dismissible: Boolean get() = true

        companion object {
            fun keyFor(id: String) = "warning:$id"
        }
    }

    /** Read-only climate card, hidden 4 s after the last change. */
    @Immutable
    data class ClimateFeedback(val climate: Climate) : OverlayEvent {
        override val key: String get() = KEY
        override val priority: OverlayPriority get() = OverlayPriority.FEEDBACK
        override val timeoutMs: Long get() = TIMEOUT_MS

        companion object {
            const val KEY = "feedback:climate"
            const val TIMEOUT_MS = 4_000L
        }
    }

    /** Volume pill, hidden 1.5 s after the last change. */
    @Immutable
    data class VolumeFeedback(val level: Int, val max: Int, val muted: Boolean) : OverlayEvent {
        override val key: String get() = KEY
        override val priority: OverlayPriority get() = OverlayPriority.FEEDBACK
        override val timeoutMs: Long get() = TIMEOUT_MS

        companion object {
            const val KEY = "feedback:volume"
            const val TIMEOUT_MS = 1_500L
        }
    }
}

/**
 * @property visible the one overlay on screen, null if none or suppressed.
 * @property waiting everything else that is active, in display order.
 * @property suppressed reverse camera or the original car screen is up: nothing is shown, but events
 *   keep queueing and timeouts keep running.
 * @property dismissed keys dismissed by the user and not yet resolved.
 */
@Immutable
data class OverlayQueueState(
    val visible: OverlayEvent? = null,
    val waiting: List<OverlayEvent> = emptyList(),
    val suppressed: Boolean = false,
    val dismissed: Set<String> = emptySet(),
)

/**
 * The single overlay arbiter shared by every page. Thread-safe; post from anywhere.
 *
 * Rules: one overlay visible at a time; higher [OverlayPriority] preempts lower (the lower one waits and
 * comes back if still active); within a priority first come first shown, except FEEDBACK where the latest
 * update wins; timed events expire on schedule even while waiting or suppressed; dismissible events,
 * once dismissed, stay hidden until resolved.
 *
 * @param scope runs the expiry timer; cancel it to stop the queue.
 */
class OverlayQueue(scope: CoroutineScope, private val clock: Clock) {

    private class Entry(
        val event: OverlayEvent,
        /** First-post sequence: FIFO position within a priority. */
        val order: Long,
        /** Last-post sequence: recency for latestWins priorities. */
        val updated: Long,
        val expiresAtMs: Long?,
    )

    private val lock = Any()
    private val entries = HashMap<String, Entry>()
    private val dismissed = HashSet<String>()
    private var suppressed = false
    private var sequence = 0L

    private val _state = MutableStateFlow(OverlayQueueState())
    val state: StateFlow<OverlayQueueState> = _state.asStateFlow()

    private val _visible = MutableStateFlow<OverlayEvent?>(null)
    val visible: StateFlow<OverlayEvent?> = _visible.asStateFlow()

    private val nextExpiryAtMs = MutableStateFlow<Long?>(null)

    init {
        scope.launch {
            nextExpiryAtMs.collectLatest { first ->
                var at = first
                while (at != null) {
                    val wait = at - clock.nowMs()
                    if (wait > 0) delay(wait)
                    // Loops again if woken early (clock bases can drift from the dispatcher's).
                    at = synchronized(lock) { publishLocked() }
                }
            }
        }
    }

    /** Shows or updates [event]. Returns false if it was ignored because the user dismissed its key. */
    fun post(event: OverlayEvent): Boolean = synchronized(lock) {
        if (event.key in dismissed) return false
        val now = clock.nowMs()
        val previous = entries[event.key]
        sequence++
        entries[event.key] = Entry(
            event = event,
            order = previous?.order ?: sequence,
            updated = sequence,
            expiresAtMs = event.timeoutMs?.let { now + it },
        )
        publishLocked()
        true
    }

    /** User closed it. Only works for dismissible events. */
    fun dismiss(key: String): Boolean = synchronized(lock) {
        val entry = entries[key] ?: return false
        if (!entry.event.dismissible) return false
        entries.remove(key)
        dismissed += key
        publishLocked()
        true
    }

    /** The condition behind [key] is gone: remove it and forget any dismissal. */
    fun resolve(key: String) {
        synchronized(lock) {
            val removed = entries.remove(key) != null
            val forgotten = dismissed.remove(key)
            if (removed || forgotten) publishLocked()
        }
    }

    fun setSuppressed(value: Boolean) {
        synchronized(lock) {
            if (suppressed == value) return
            suppressed = value
            publishLocked()
        }
    }

    /** Drops expired entries, publishes the new state and returns the next expiry time, if any. */
    private fun publishLocked(): Long? {
        val now = clock.nowMs()
        entries.values.removeAll { it.expiresAtMs != null && it.expiresAtMs <= now }

        val ordered = entries.values.sortedWith(DISPLAY_ORDER).map { it.event }
        val shown = if (suppressed) null else ordered.firstOrNull()
        _state.value = OverlayQueueState(
            visible = shown,
            waiting = if (shown == null) ordered else ordered.drop(1),
            suppressed = suppressed,
            dismissed = dismissed.toSet(),
        )
        _visible.value = shown

        val next = entries.values.mapNotNull { it.expiresAtMs }.minOrNull()
        nextExpiryAtMs.value = next
        return next
    }

    private companion object {
        val DISPLAY_ORDER: Comparator<Entry> = Comparator { a, b ->
            val byPriority = b.event.priority.rank.compareTo(a.event.priority.rank)
            when {
                byPriority != 0 -> byPriority
                a.event.priority.latestWins -> b.updated.compareTo(a.updated)
                else -> a.order.compareTo(b.order)
            }
        }
    }
}
