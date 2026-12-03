package app.clahome.ui.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import app.clahome.ui.theme.LocalAnimate

/**
 * [now] read once per frame, for a drawing that is a pure function of time (the switch-on cover's gauge,
 * `ui/overlay/StartupCover.kt`). Read it only in the draw phase, so each frame redraws without recomposing. With
 * [LocalAnimate] off (the screenshot tests) it is read once and never ticks. The loop restarts when [key] changes.
 */
@Composable
fun rememberFrameTime(key: Any?, now: () -> Long): State<Long> {
    val time = remember { mutableLongStateOf(now()) }
    if (LocalAnimate.current) {
        LaunchedEffect(key) {
            while (true) withFrameMillis { time.longValue = now() }
        }
    }
    return time
}
