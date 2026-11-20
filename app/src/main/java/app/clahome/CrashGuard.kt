package app.clahome

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import app.clahome.car.BootId
import app.clahome.core.Packages
import java.io.File

/**
 * Crash-loop guard for a HOME that lives in /system/priv-app (REQUIREMENTS H1, H6). Android 9 drops the preferred
 * HOME after repeated crashes only for non-system apps, so without this a build that crashes on start would loop
 * "CLA Home keeps stopping" on every ignition with no stock launcher, and with it no MainService (CAN, BT, radio).
 *
 * Every uncaught exception is recorded (device-protected storage, so it works before unlock). [MAX_CRASHES] crashes
 * within [WINDOW_MS] in one boot trip safe mode for the installed APK: our UI and service stay off, our HOME
 * preference is cleared so the stock launcher (HOME priority 1000) takes over, and the stock Launcher is started,
 * which starts its MainService. Safe mode ends when a different APK is installed (deploy/install.sh also deletes the
 * file). The record holds timestamps only.
 */
internal object CrashGuard {
    const val MAX_CRASHES = 3
    const val WINDOW_MS = 120_000L
    private const val TAG = "CrashGuard"
    private const val FILE = "crash_guard"
    private const val STOCK_LAUNCHER_ACTIVITY = "com.touchus.benchilauncher.Launcher"

    /** The guard's state; pure so the trip rule is unit-tested. [times] are elapsedRealtime values in [boot]. */
    data class State(val build: String = "", val boot: String = "", val times: List<Long> = emptyList(), val tripped: String = "")

    /** Records a crash at [nowMs] for [build] in [boot]. */
    fun afterCrash(s: State, build: String, boot: String, nowMs: Long): State {
        val earlier = if (s.build == build && s.boot == boot) s.times else emptyList()
        val recent = (earlier + nowMs).filter { nowMs - it in 0..WINDOW_MS }.takeLast(MAX_CRASHES)
        val tripped = when {
            recent.size >= MAX_CRASHES -> build
            s.tripped == build -> build
            else -> ""
        }
        return State(build, boot, recent, tripped)
    }

    fun isTripped(s: State, build: String): Boolean = s.tripped.isNotEmpty() && s.tripped == build

    fun install(context: Context) {
        if (Build.FINGERPRINT == "robolectric") return // JVM tests share one process across many apps.
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val build = buildStamp(app)
                val next = afterCrash(read(app), build, BootId.current, SystemClock.elapsedRealtime())
                write(app, next)
                if (isTripped(next, build)) Log.e(TAG, "Crashed $MAX_CRASHES times in ${WINDOW_MS / 1000} s: safe mode")
            } catch (_: Throwable) {
                // Never make a crash worse.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Safe mode is on for the APK installed now. */
    fun isTripped(context: Context): Boolean = try {
        isTripped(read(context.applicationContext), buildStamp(context.applicationContext))
    } catch (_: RuntimeException) {
        false
    }

    /** Hands HOME to the stock launcher: clears our HOME preference (own package: no permission needed) and starts it. */
    @Suppress("DEPRECATION") // The only API that drops our own preferred HOME on Android 9.
    fun handOverToStock(context: Context) {
        try {
            context.packageManager.clearPackagePreferredActivities(context.packageName)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not clear the HOME preference: ${e.javaClass.simpleName}")
        }
        try {
            context.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .setComponent(ComponentName(Packages.STOCK_LAUNCHER, STOCK_LAUNCHER_ACTIVITY))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not start the stock launcher: ${e.javaClass.simpleName}")
        }
    }

    /** Identifies the installed APK: a new push to /system/priv-app changes its size or time stamp. */
    private fun buildStamp(context: Context): String {
        val apk = File(context.applicationInfo.sourceDir)
        return "${apk.lastModified()}:${apk.length()}"
    }

    private fun file(context: Context) = File(context.createDeviceProtectedStorageContext().filesDir, FILE)

    private fun read(context: Context): State {
        val f = file(context)
        if (!f.isFile) return State()
        val map = f.readLines().mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        return State(
            build = map["build"].orEmpty(),
            boot = map["boot"].orEmpty(),
            times = map["times"].orEmpty().split(',').mapNotNull { it.toLongOrNull() },
            tripped = map["tripped"].orEmpty(),
        )
    }

    private fun write(context: Context, s: State) {
        file(context).writeText("build=${s.build}\nboot=${s.boot}\ntimes=${s.times.joinToString(",")}\ntripped=${s.tripped}\n")
    }
}
