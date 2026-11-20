package app.clahome.core

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/**
 * Monotonic time source. Every `...AtMs` / `...UntilMs` field in the contracts uses this base
 * (SystemClock.elapsedRealtime on the device, the same base as PlaybackState). Only differences
 * between values are meaningful. Wall-clock time (for the clock and date) comes from System.currentTimeMillis.
 */
fun interface Clock {
    fun nowMs(): Long

    companion object {
        val Elapsed: Clock = Clock { SystemClock.elapsedRealtime() }
    }
}

class AppDispatchers(
    val main: CoroutineDispatcher = Dispatchers.Main.immediate,
    val default: CoroutineDispatcher = Dispatchers.Default,
    val io: CoroutineDispatcher = Dispatchers.IO,
)

/**
 * Process-wide environment handed to every module factory.
 *
 * @property context the application context (never an Activity).
 * @property scope lives as long as the process. Background work that must outlive any screen
 *   (log reader, handoff) runs here; anything tied to visibility must also observe
 *   [AppServices.homeVisible] or the standby state and pause itself.
 */
class AppEnvironment(
    val context: Context,
    val scope: CoroutineScope,
    val clock: Clock = Clock.Elapsed,
    val dispatchers: AppDispatchers = AppDispatchers(),
)
