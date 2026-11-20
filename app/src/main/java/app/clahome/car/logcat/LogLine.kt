package app.clahome.car.logcat

/**
 * One `logcat -v time` line: `11-20 17:05:39.870 D/listenlogread( 2099): <<<onHandleIdriver ...`, or with
 * `-v uid` (what [LogcatReader] asks for): `11-20 17:05:39.870 D/listenlogread( 1000: 2099): ...`.
 * Parsed without regex because it runs for every line the reader sees.
 *
 * The uid is printed by logcat from the writer's credentials (logd takes it from SO_PEERCRED), so unlike the tag
 * and the message it can't be forged by the app that wrote the line. logcat prints names of 5 chars or fewer
 * ("root", "shell") and the number otherwise; the system uid's name ("system") is longer, so it is always "1000".
 */
data class LogLine(
    /** `MM-dd HH:mm:ss.SSS` exactly as printed; used to recognise a line seen before and to resume after it. */
    val time: String,
    val level: Char,
    val tag: String,
    val message: String,
    /** Process id of the writer (the stock launcher's, for every line we accept); 0 if unparseable. */
    val pid: Int = 0,
    /** Writer uid: [UID_ABSENT] without `-v uid`, [UID_NAMED] for a short user name (never the system uid). */
    val uid: Int = UID_ABSENT,
) {
    companion object {
        private const val TIME_LEN = 18 // "11-20 17:05:39.870"

        /** The line has no uid field (fixtures, or a logcat without `-v uid`). */
        const val UID_ABSENT = -1

        /** logcat printed a user name ("root", "shell", ...): never the system uid, whose name is too long. */
        const val UID_NAMED = -2

        /** android.os.Process.SYSTEM_UID: the stock launcher runs as `sharedUserId=android.uid.system`. */
        const val SYSTEM_UID = 1000

        fun parse(raw: String): LogLine? {
            val line = raw.trimEnd('\r', '\n', ' ')
            if (line.length < TIME_LEN + 4 || line[2] != '-' || line[5] != ' ' || line[8] != ':') return null
            val time = line.substring(0, TIME_LEN)
            if (line[TIME_LEN] != ' ' || line[TIME_LEN + 2] != '/') return null
            val level = line[TIME_LEN + 1]
            // The tag ends at the "(" that opens the uid/pid; tags may contain '$' and '.', never "): ".
            val headerEnd = line.indexOf("): ", TIME_LEN + 3)
            if (headerEnd < 0) return null
            val pidStart = line.lastIndexOf('(', headerEnd)
            if (pidStart <= TIME_LEN + 3) return null
            val tag = line.substring(TIME_LEN + 3, pidStart)
            val colon = line.indexOf(':', pidStart + 1).takeIf { it in 0 until headerEnd }
            val uid = if (colon == null) UID_ABSENT else parseUid(line, pidStart + 1, colon)
            val pid = parseNumber(line, (colon ?: pidStart) + 1, headerEnd)
            return LogLine(time, level, tag, line.substring(headerEnd + 3), pid, uid)
        }

        /** " 1000" → 1000, "10123" → 10123, " root" → [UID_NAMED]. */
        private fun parseUid(line: String, from: Int, to: Int): Int {
            val n = parseNumber(line, from, to)
            if (n > 0 || (from until to).any { line[it] == '0' }) return n
            return UID_NAMED
        }

        /** Digits between [from] and [to] ("( 2099)"), without allocating; 0 if anything else is there. */
        private fun parseNumber(line: String, from: Int, to: Int): Int {
            var n = 0
            for (i in from until to) {
                val c = line[i]
                if (c == ' ') continue
                if (c !in '0'..'9' || n > 9_999_999) return 0
                n = n * 10 + (c - '0')
            }
            return n
        }
    }
}

/**
 * Which lines are the stock launcher's own (REQUIREMENTS I2): any app can write a log line with any tag, but not with
 * the system uid. Once a line with a uid field has been seen, only lines from [LogLine.SYSTEM_UID] are accepted.
 * Lines without a uid field are accepted only until then: fixture logs, and the fallback for a logcat that ignores
 * `-v uid` (then the source is no better than before, and [degraded] says so). Not thread-safe; one caller.
 */
class LogOriginFilter {
    var uidSeen = false
        private set

    /** Lines dropped because another uid wrote them with a stock tag. */
    var rejected = 0L
        private set

    /** No line has carried a uid yet: forged lines can't be told apart (diagnostics). */
    val degraded: Boolean get() = !uidSeen

    fun accept(line: LogLine): Boolean {
        if (line.uid == LogLine.UID_ABSENT) {
            if (!uidSeen) return true
            rejected++
            return false
        }
        uidSeen = true
        if (line.uid == LogLine.SYSTEM_UID) return true
        rejected++
        return false
    }
}
