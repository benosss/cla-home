package app.clahome.car

import app.clahome.car.logcat.LogLine
import java.io.File

/** Real car captures from docs/fixtures/logs (read-only). */
object Fixtures {
    private val dir: File by lazy {
        generateSequence(File(System.getProperty("user.dir")!!).absoluteFile) { it.parentFile }
            .map { File(it, "docs/fixtures/logs") }
            .first { it.isDirectory }
    }

    fun lines(name: String): List<String> = File(dir, name).readLines(Charsets.UTF_8)

    /** Log time of day in ms ("11-20 17:05:39.870" -> ms since midnight), used as the test clock. */
    fun timeMs(line: String): Long? {
        val t = LogLine.parse(line)?.time ?: return null
        return timeOfDay(t.substring(6))
    }

    fun timeOfDay(hms: String): Long {
        val (h, m, rest) = hms.split(':')
        val (s, ms) = rest.split('.')
        return ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + ms.toLong()
    }
}
