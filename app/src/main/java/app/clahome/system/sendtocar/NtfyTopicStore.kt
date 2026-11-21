package app.clahome.system.sendtocar

import android.content.Context
import java.io.File
import java.io.IOException

/**
 * Result of reading the provisioned ntfy topic. Only [Valid] carries the topic; every other case names why the relay
 * is off with a fixed, non-secret text the Settings card can show as `RelayStatus.lastError`.
 */
internal sealed interface TopicLoad {
    /** SECRET: [topic] is never logged, shown as text or put in exception messages. */
    class Valid(val topic: String) : TopicLoad {
        override fun toString(): String = "Valid(<topic>)"
    }

    /** No file: the unit was never provisioned (or the topic was removed). */
    data object Missing : TopicLoad

    /** A file is there but doesn't hold a topic (wrong characters or length, or too large). */
    data object Invalid : TopicLoad

    /** The file exists but can't be read (permissions, I/O error). */
    data object Unreadable : TopicLoad

    /** A fixed name for logs (R8 renames the classes in release builds). Never contains the topic. */
    val kind: String
        get() = when (this) {
            is Valid -> "valid"
            Missing -> "missing"
            Invalid -> "invalid"
            Unreadable -> "unreadable"
        }

    /** Why the relay is disabled, for `RelayStatus.lastError`; null for [Valid]. Never contains the topic. */
    val disabledReason: String?
        get() = when (this) {
            is Valid -> null
            Missing -> "Not set up: run deploy/provision-ntfy.sh"
            Invalid -> "Topic on the unit is invalid: run deploy/provision-ntfy.sh again"
            Unreadable -> "Topic on the unit is unreadable: run deploy/provision-ntfy.sh again"
        }
}

/** Where the relay gets its topic from. Blocking: call it off the main thread. */
internal fun interface TopicSource {
    fun load(): TopicLoad
}

/**
 * Reads the Send-to-CLA topic that deploy/provision-ntfy.sh writes into the app's device-protected storage
 * (`/data/user_de/0/app.clahome/files/ntfy_topic`, owned by our uid, mode 600; docs/SEND-TO-CAR.md section 1).
 * Device-protected storage is readable right after a cold boot, before any user unlock. The topic is not in the APK
 * (REQUIREMENTS C6, owner decision 2026-11-21).
 *
 * Every call reads the file again (the relay calls it at start and on every wake), so a topic provisioned or rotated
 * without a reinstall is picked up after the app restarts or the unit wakes. Reads are bounded to
 * [MAX_FILE_BYTES]; surrounding whitespace (a trailing newline) is trimmed; the rest must be a valid topic
 * ([NtfyProtocol.parseTopic]).
 */
internal class NtfyTopicStore(private val file: () -> File) : TopicSource {

    constructor(context: Context) : this({ File(context.createDeviceProtectedStorageContext().filesDir, FILE_NAME) })

    override fun load(): TopicLoad {
        val f = try {
            file()
        } catch (_: RuntimeException) {
            // No data dir (the context can't create files/): same as never provisioned.
            return TopicLoad.Missing
        }
        return try {
            if (!f.exists()) return TopicLoad.Missing
            if (!f.isFile) return TopicLoad.Invalid
            val bytes = readBounded(f) ?: return TopicLoad.Invalid
            // Non-ASCII bytes decode to U+FFFD, which no topic contains.
            val topic = NtfyProtocol.parseTopic(String(bytes, Charsets.US_ASCII)) ?: return TopicLoad.Invalid
            TopicLoad.Valid(topic)
        } catch (_: IOException) {
            TopicLoad.Unreadable
        } catch (_: SecurityException) {
            TopicLoad.Unreadable
        }
    }

    /** The file's bytes, or null if it holds more than [MAX_FILE_BYTES]. Never reads more than one byte past that. */
    private fun readBounded(f: File): ByteArray? = f.inputStream().use { input ->
        val buffer = ByteArray(MAX_FILE_BYTES + 1)
        var n = 0
        while (n < buffer.size) {
            val read = input.read(buffer, n, buffer.size - n)
            if (read < 0) break
            n += read
        }
        if (n > MAX_FILE_BYTES) null else buffer.copyOf(n)
    }

    companion object {
        /** File name inside the device-protected `files/` dir. deploy/common.sh (`NTFY_FILE_DEVICE`) uses the same. */
        const val FILE_NAME = "ntfy_topic"

        /** The longest topic plus generous room for whitespace; anything larger is not a topic file. */
        const val MAX_FILE_BYTES = 256
    }
}
