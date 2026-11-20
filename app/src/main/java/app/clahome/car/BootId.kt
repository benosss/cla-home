package app.clahome.car

import android.os.SystemClock
import java.io.File

/**
 * Identifies the current boot, so values that only make sense within one boot (process ids, ACC state) are not
 * trusted after a reboot. `/proc/sys/kernel/random/boot_id` is stable for the whole boot; the fallback, the boot
 * time derived from the wall clock, moves when the car or the network sets the clock, so it is only a fallback.
 */
internal object BootId {
    private const val PATH = "/proc/sys/kernel/random/boot_id"

    val current: String by lazy {
        runCatching { File(PATH).readText().trim() }.getOrNull()?.takeIf { it.length in 8..64 }
            ?: "t" + (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000L
    }
}
