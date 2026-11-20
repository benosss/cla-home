package app.clahome.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow

/** Phone call state from the stock Bluetooth module (decoded from its log traffic). */
sealed interface CallState {
    data object Idle : CallState

    data class Ringing(val name: String?, val number: String?) : CallState

    data class Dialing(val name: String?, val number: String?) : CallState

    /** [sinceMs] uses the [Clock] base. */
    data class Active(val name: String?, val number: String?, val sinceMs: Long) : CallState

    val isActive: Boolean get() = this !is Idle
}

@Immutable
data class CallLogEntry(
    val name: String?,
    val number: String?,
    val direction: Direction,
    /** Wall-clock time (System.currentTimeMillis base), shown to the user. */
    val atWallMs: Long,
) {
    enum class Direction { INCOMING, OUTGOING, MISSED }
}

interface CallSource {
    val state: StateFlow<CallState>

    /** Most recent first; at most 6 entries are shown. Empty if the BT protocol doesn't expose a log. */
    val recent: StateFlow<List<CallLogEntry>>

    /** Name of the phone connected to the stock BT module, if known. */
    val connectedPhone: StateFlow<String?>

    /** Best effort through the stock BT service; falls back to opening the stock phone screen. */
    fun answer()

    fun hangUp()
}
