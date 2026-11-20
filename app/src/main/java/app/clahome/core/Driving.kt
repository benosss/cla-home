package app.clahome.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow

enum class SpeedSource { CAN, GPS, NONE }

/**
 * @property moving speed > [MOVING_THRESHOLD_KMH]. Drives the lockouts: no video or keyboard, lists capped
 *   at 6 rows, no seeking, Apps tiles locked except Waze.
 * @property night low beam on: dim art to 70 %, glow to 15 %, whites to #E0E0E0.
 */
@Immutable
data class DrivingState(
    val speedKmh: Int = 0,
    val moving: Boolean = false,
    val night: Boolean = false,
    val speedSource: SpeedSource = SpeedSource.NONE,
) {
    companion object {
        const val MOVING_THRESHOLD_KMH = 5
    }
}

/** Speed from CAN 0x35, GPS as fallback. */
interface DrivingStateProvider {
    val state: StateFlow<DrivingState>
}
