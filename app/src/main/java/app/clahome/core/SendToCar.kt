package app.clahome.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow

/** State of the Waze "Send to CLA" relay (docs/REQUIREMENTS.md C6). */
enum class RelayState {
    /** No valid topic provisioned on the unit (deploy/provision-ntfy.sh); lastError says why, null before the first read. */
    DISABLED,
    CONNECTING,
    LISTENING,

    /** No network, or backing off after an error. */
    OFFLINE,

    /** Screen off or MCU standby. */
    PAUSED,
}

@Immutable
data class RelayStatus(
    val state: RelayState = RelayState.DISABLED,
    val lastMessageAtMs: Long? = null,
    val lastError: String? = null,
)

/** A destination accepted from the iPhone and handed to Waze. [label] is display-only and is never logged. */
@Immutable
data class SharedRoute(val label: String, val receivedAtMs: Long)

/**
 * The phone → ntfy.sh → car relay. Implemented in system/; the UI only shows status and the setup QR code.
 */
interface SendToCarRelay {
    val status: StateFlow<RelayStatus>

    /** The last accepted route, for the brief "Route from iPhone" feedback. */
    val lastRoute: StateFlow<SharedRoute?>

    /**
     * The publish URL the iPhone Shortcut posts to, or null when disabled. SECRET: render it only as the QR
     * code on the Settings page (not in screenshots or tests; use a fake there), and never log it.
     */
    fun publishUrl(): String?
}
