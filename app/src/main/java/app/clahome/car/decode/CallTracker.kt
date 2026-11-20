package app.clahome.car.decode

import app.clahome.core.CallLogEntry
import app.clahome.core.CallState

/**
 * Call state from the stock BT module's log (tag `...bluetooth.BluetoothProtocolAnalyzer2`, prefix `tag-bt2`),
 * following `BluetoothProtocolAnalyzer2` and the bc8mp protocol:
 *
 * | Line | Meaning |
 * | --- | --- |
 * | `ID: onIncomingCall() <number>` | ringing |
 * | `IR: onPhoneCallingOut() <number>`, `IC: onCallOut()` | dialing |
 * | `IG: ...` | talking |
 * | `IF: ...` | hung up |
 * | `IA: ...` / `IB: ...` | HFP disconnected / connected |
 * | `MG: onPhoneStatus() <EPhoneStatus>` | module status (CONNECTED = idle, TALKING, ...) |
 * | `PB: name=<n> number=<x>`, `PD: ...` | phonebook / call-record entry (used only to name callers, kept in memory) |
 * | ` hexstring: MX0<12-char address><name>` | the connected phone's name |
 *
 * Names and numbers stay in memory and are never logged. Not thread-safe; one caller.
 */
class CallTracker(private val wallClock: () -> Long) {

    var state: CallState = CallState.Idle
        private set
    var recent: List<CallLogEntry> = emptyList()
        private set
    var connectedPhone: String? = null
        private set

    private val phonebook = LinkedHashMap<String, String>()
    private var callStartWallMs = 0L
    private var callDirection = CallLogEntry.Direction.INCOMING
    private var lastCallEventAtMs = 0L

    /** [apply] time of the last line from the BT module (any line, not only call events). */
    var lastBtLineAtMs = 0L
        private set

    /**
     * Applies one BT log message. [live] = false for lines replayed from the log buffer at start-up: they
     * update the phone connection and phonebook but never start a call (it may have ended long ago).
     * Returns true if anything observable changed.
     */
    fun apply(message: String, nowMs: Long, live: Boolean): Boolean {
        val body = message.substringAfter(PREFIX, missingDelimiterValue = "").ifEmpty { return false }
        if (live) lastBtLineAtMs = nowMs
        val before = Triple(state, recent, connectedPhone)
        when {
            body.startsWith(" hexstring: MX0") -> deviceName(body.removePrefix(" hexstring: MX0"))
            body.startsWith("PB: ") -> phonebookEntry(body.removePrefix("PB: "))
            body.startsWith("PD: ") -> phonebookEntry(body.removePrefix("PD: "))
            body.startsWith("IA:") -> { connectedPhone = null; endCall() }
            body.startsWith("IB:") -> if (connectedPhone == null) connectedPhone = DEFAULT_PHONE_NAME
            body.startsWith("MG: onPhoneStatus() ") -> status(body.removePrefix("MG: onPhoneStatus() ").trim(), nowMs, live)
            !live -> Unit
            body.startsWith("ID: onIncomingCall() ") -> ring(body.removePrefix("ID: onIncomingCall() ").trim(), nowMs)
            body.startsWith("IR: onPhoneCallingOut() ") -> dial(body.removePrefix("IR: onPhoneCallingOut() ").trim(), nowMs)
            body.startsWith("IC:") -> dial(null, nowMs)
            body.startsWith("IG:") -> talk(nowMs)
            body.startsWith("IF:") -> endCall()
        }
        return before != Triple(state, recent, connectedPhone)
    }

    /**
     * Safety net for a missed end-of-call line: a ringing/dialing state with no call event for [timeoutMs] is
     * dropped, and an active call once the BT module has logged nothing at all for [activeTimeoutMs] (a stuck
     * "active" call would keep the wheel's Answer/Hang-up from skipping tracks for the rest of the drive, F1).
     */
    fun expire(nowMs: Long, timeoutMs: Long = 120_000L, activeTimeoutMs: Long = ACTIVE_TIMEOUT_MS): Boolean {
        val s = state
        val expired = when (s) {
            is CallState.Ringing, is CallState.Dialing -> nowMs - lastCallEventAtMs > timeoutMs
            is CallState.Active -> nowMs - maxOf(lastCallEventAtMs, lastBtLineAtMs) > activeTimeoutMs
            CallState.Idle -> false
        }
        if (expired) endCall()
        return expired
    }

    private fun status(status: String, nowMs: Long, live: Boolean) {
        when (status) {
            "UNCONNECT", "INITIALIZING" -> { connectedPhone = null; endCall() }
            "CONNECTING" -> endCall()
            "CONNECTED" -> {
                if (connectedPhone == null) connectedPhone = DEFAULT_PHONE_NAME
                endCall()
            }
            "INCOMING_CALL" -> if (live && state !is CallState.Ringing) ring(null, nowMs)
            "CALLING_OUT" -> if (live && state !is CallState.Dialing) dial(null, nowMs)
            "TALKING", "MULTI_TALKING" -> if (live) talk(nowMs)
        }
    }

    private fun ring(number: String?, nowMs: Long) {
        val n = number.cleanNumber()
        val current = state
        // The module may report the status before the number: keep whichever we have.
        val keep = (current as? CallState.Ringing)?.number
        val num = n ?: keep
        if (current is CallState.Idle) begin(nowMs, CallLogEntry.Direction.INCOMING)
        state = CallState.Ringing(name = nameFor(num), number = num)
        lastCallEventAtMs = nowMs
    }

    private fun dial(number: String?, nowMs: Long) {
        val current = state
        val num = number.cleanNumber() ?: (current as? CallState.Dialing)?.number
        if (current is CallState.Idle) begin(nowMs, CallLogEntry.Direction.OUTGOING)
        state = CallState.Dialing(name = nameFor(num), number = num)
        lastCallEventAtMs = nowMs
    }

    private fun talk(nowMs: Long) {
        val (name, number) = when (val s = state) {
            is CallState.Ringing -> s.name to s.number
            is CallState.Dialing -> s.name to s.number
            is CallState.Active -> return
            CallState.Idle -> { begin(nowMs, CallLogEntry.Direction.INCOMING); null to null }
        }
        state = CallState.Active(name = name, number = number, sinceMs = nowMs)
        lastCallEventAtMs = nowMs
    }

    private fun begin(nowMs: Long, direction: CallLogEntry.Direction) {
        callStartWallMs = wallClock()
        callDirection = direction
        lastCallEventAtMs = nowMs
    }

    private fun endCall() {
        val entry = when (val s = state) {
            CallState.Idle -> null
            is CallState.Ringing -> CallLogEntry(s.name, s.number, CallLogEntry.Direction.MISSED, callStartWallMs)
            is CallState.Dialing -> CallLogEntry(s.name, s.number, CallLogEntry.Direction.OUTGOING, callStartWallMs)
            is CallState.Active -> CallLogEntry(s.name, s.number, callDirection, callStartWallMs)
        }
        state = CallState.Idle
        if (entry != null) recent = (listOf(entry) + recent).take(MAX_RECENT)
    }

    private fun deviceName(rest: String) {
        if (rest.length <= ADDRESS_LEN) return
        val name = rest.substring(ADDRESS_LEN).trim().take(MAX_NAME)
        if (name.isNotEmpty()) connectedPhone = name
    }

    private fun phonebookEntry(rest: String) {
        val name = rest.substringAfter("name=", "").substringBefore(" number=").trim()
        val number = rest.substringAfter(" number=", "").trim()
        val key = number.phoneKey() ?: return
        if (name.isEmpty()) return
        if (phonebook.size >= MAX_PHONEBOOK && key !in phonebook) phonebook.remove(phonebook.keys.first())
        phonebook[key] = name.take(MAX_NAME)
    }

    private fun nameFor(number: String?): String? = number?.phoneKey()?.let { phonebook[it] }

    private fun String?.cleanNumber(): String? =
        this?.trim()?.take(MAX_NAME)?.takeIf { s -> s.any { it.isDigit() } }

    /** Last 9 digits: matches "+44 7700 900123" with "07700900123". */
    private fun String.phoneKey(): String? = filter { it.isDigit() }.takeLast(9).takeIf { it.length >= 5 }

    companion object {
        /** An active call with no BT log line at all for this long is considered over (DEVICE-VERIFY with real calls). */
        const val ACTIVE_TIMEOUT_MS = 15 * 60_000L
        private const val PREFIX = "tag-bt2"
        private const val ADDRESS_LEN = 12
        private const val MAX_RECENT = 6
        private const val MAX_NAME = 48
        private const val MAX_PHONEBOOK = 3_000
        private const val DEFAULT_PHONE_NAME = "Phone"
    }
}
