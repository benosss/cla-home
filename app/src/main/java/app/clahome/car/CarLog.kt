package app.clahome.car

import android.util.Log

/**
 * `android.util.Log` for the car area that is also safe in plain JVM unit tests (where the framework stub
 * throws). Rare, short messages only, and never log line content: the BT lines carry phone numbers and
 * phonebook names (REQUIREMENTS I4).
 */
internal object CarLog {
    fun i(tag: String, message: String) = write { Log.i(tag, message) }

    fun w(tag: String, message: String) = write { Log.w(tag, message) }

    private inline fun write(block: () -> Unit) {
        try {
            block()
        } catch (_: RuntimeException) {
            // JVM unit tests: no logging backend.
        }
    }
}
