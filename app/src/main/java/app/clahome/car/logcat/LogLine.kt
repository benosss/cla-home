package app.clahome.car.logcat

/**
 * One `logcat -v time` line: `11-20 17:05:39.870 D/listenlogread( 2099): <<<onHandleIdriver ...`.
 * Parsed without regex because it runs for every line the reader sees.
 */
data class LogLine(
    /** `MM-dd HH:mm:ss.SSS` exactly as printed; only used to recognise a line seen before. */
    val time: String,
    val level: Char,
    val tag: String,
    val message: String,
) {
    companion object {
        private const val TIME_LEN = 18 // "11-20 17:05:39.870"

        fun parse(raw: String): LogLine? {
            val line = raw.trimEnd('\r', '\n', ' ')
            if (line.length < TIME_LEN + 4 || line[2] != '-' || line[5] != ' ' || line[8] != ':') return null
            val time = line.substring(0, TIME_LEN)
            if (line[TIME_LEN] != ' ' || line[TIME_LEN + 2] != '/') return null
            val level = line[TIME_LEN + 1]
            // The tag ends at the "(" that opens the pid; tags may contain '$' and '.', never "): ".
            val headerEnd = line.indexOf("): ", TIME_LEN + 3)
            if (headerEnd < 0) return null
            val pidStart = line.lastIndexOf('(', headerEnd)
            if (pidStart <= TIME_LEN + 3) return null
            val tag = line.substring(TIME_LEN + 3, pidStart)
            return LogLine(time, level, tag, line.substring(headerEnd + 3))
        }
    }
}
