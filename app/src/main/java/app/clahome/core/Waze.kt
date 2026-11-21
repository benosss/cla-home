package app.clahome.core

import android.content.Context
import android.graphics.Rect
import android.view.View
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow

enum class WazeStrategy {
    /** Hidden `android.app.ActivityView` (virtual display owned by us), via reflection. */
    ACTIVITY_VIEW,

    /** Freeform window launched with ActivityOptions.setLaunchBounds over the panel rect. */
    FREEFORM,

    /** A tile that opens Waze full screen. */
    TILE,
}

@Immutable
data class WazeDiagnostics(
    val preferred: WazeStrategy = WazeStrategy.ACTIVITY_VIEW,
    /** The strategy that is actually working, null while starting or after all failed. */
    val active: WazeStrategy? = null,
    val lastError: String? = null,
    /** Recent human-readable events, newest last (bounded). */
    val log: List<String> = emptyList(),
)

/** Hosts the real, interactive Waze app inside the Home screen's right panel. */
interface WazeHost {
    /** Strategy currently in use. */
    val strategy: StateFlow<WazeStrategy>
    val diagnostics: StateFlow<WazeDiagnostics>

    /** Runtime-selectable; falls back down the list if the preferred one fails. */
    fun setPreferredStrategy(strategy: WazeStrategy)

    /** The view the UI puts in the panel (via AndroidView). Called with the Activity context. */
    fun createPanelView(context: Context): View

    /**
     * Panel rectangle in screen pixels, or null when the panel isn't on screen (other page, Home hidden),
     * so a freeform window can be moved away.
     */
    fun setPanelBounds(rectPx: Rect?)

    fun openFullScreen()

    /**
     * The panel's search button: Waze full screen with room for its "Where to?" search. Waze has no documented link
     * that opens its search screen, so the default is full screen.
     */
    fun openSearch() = openFullScreen()

    /** Night (low beam): anything the host draws itself follows the night whites (A11). */
    fun setNightMode(night: Boolean) {}
}

enum class Maneuver {
    STRAIGHT,
    SLIGHT_LEFT,
    LEFT,
    SHARP_LEFT,
    SLIGHT_RIGHT,
    RIGHT,
    SHARP_RIGHT,
    U_TURN,
    ROUNDABOUT,
    EXIT,
    ARRIVE,
    UNKNOWN,
}

/** Next turn while Waze navigates, parsed from its ongoing notification. */
@Immutable
data class NextTurn(
    val maneuver: Maneuver,
    /** As Waze shows it, e.g. "300 m". */
    val distanceLabel: String,
    val street: String?,
    val updatedAtMs: Long,
)

interface NextTurnSource {
    /** null when not navigating or no notification access. */
    val nextTurn: StateFlow<NextTurn?>
}
