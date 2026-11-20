package app.clahome.ui

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object Format {
    fun time(wallMs: Long, is24h: Boolean): String =
        SimpleDateFormat(if (is24h) "HH:mm" else "h:mm", Locale.getDefault()).format(Date(wallMs))

    fun date(wallMs: Long): String = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date(wallMs))

    fun duration(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    fun hoursMinutes(minutes: Int?): String? = minutes?.let { "%d:%02d".format(it / 60, it % 60) }

    fun temp(c: Float?): String? = c?.let { if (it == Math.round(it).toFloat()) "%.0f°".format(it) else "%.1f°".format(it) }

    fun number(n: Number?): String? = n?.let { String.format(Locale.UK, "%,d", it.toLong()) }

    fun initials(name: String?): String {
        val parts = name.orEmpty().split(' ').filter { it.firstOrNull()?.isLetter() == true }
        return when {
            parts.isEmpty() -> "?"
            parts.size == 1 -> parts[0].take(1).uppercase()
            else -> (parts.first().take(1) + parts.last().take(1)).uppercase()
        }
    }
}

/** Wall-clock time that ticks on the minute (or every [tickMs]) while started; static in screenshot tests. */
@Composable
internal fun rememberWallTime(tickMs: Long = 60_000L): State<Long> {
    val clock = LocalWallClock.current
    val animate = LocalAnimate.current
    val state = remember { mutableLongStateOf(clock()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(animate, tickMs, lifecycle) {
        state.longValue = clock()
        if (!animate) return@LaunchedEffect
        // No ticking while Home is stopped (hidden, screen off).
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                state.longValue = clock()
                delay(tickMs - state.longValue % tickMs)
            }
        }
    }
    return state
}

/** Monotonic time ticking every [tickMs] while [active] and started, for progress and call duration. */
@Composable
internal fun rememberTicker(clock: () -> Long, tickMs: Long, active: Boolean): State<Long> {
    val animate = LocalAnimate.current
    val state = remember { mutableLongStateOf(clock()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(active, animate, tickMs, lifecycle) {
        state.longValue = clock()
        if (!active || !animate) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                state.longValue = clock()
                delay(tickMs)
            }
        }
    }
    return state
}

@Composable
internal fun is24Hour(): Boolean = DateFormat.is24HourFormat(LocalContext.current)
