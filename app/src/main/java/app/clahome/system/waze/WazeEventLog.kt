package app.clahome.system.waze

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * The last [capacity] Waze host events, newest last, each stamped with the wall-clock time of day: "[12:34:56] text".
 * They go to the diagnostics snapshot (service dump, Settings) through [app.clahome.core.WazeDiagnostics.log].
 *
 * The stamp is bracketed so the dump's phone-number scrubber never joins its digits with digits in the text. Texts
 * are fixed strings from this package: no names, places, SSIDs or secrets.
 */
internal class WazeEventLog(
    private val capacity: Int = CAPACITY,
    private val wallClockMs: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val entries = ArrayDeque<String>()

    /** Adds [message] and returns the current list (oldest first). */
    fun add(message: String): List<String> {
        entries.addLast("[${stamp(wallClockMs(), zone())}] $message")
        while (entries.size > capacity) entries.removeFirst()
        return entries.toList()
    }

    companion object {
        const val CAPACITY = 10

        fun stamp(ms: Long, zone: ZoneId): String {
            val t = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime()
            return String.format(Locale.ROOT, "%02d:%02d:%02d", t.hour, t.minute, t.second)
        }
    }
}
