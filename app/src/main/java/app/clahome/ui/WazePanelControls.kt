package app.clahome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.clahome.ui.components.tap
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px

/** Size of the buttons over the Waze panel (expand and search, both drawn by the panel). */
internal const val WAZE_BUTTON = 80

/** Inset of those buttons from the panel's top-right corner, and the gap between them. */
internal const val WAZE_BUTTON_INSET = 24
internal const val WAZE_BUTTON_GAP = 16

/** The expand button's x inside the panel: its top-right corner, inset [WAZE_BUTTON_INSET]. */
internal const val WAZE_EXPAND_X = Tokens.WAZE_W - WAZE_BUTTON_INSET - WAZE_BUTTON

/** Search's x inside the panel: left of the expand button. */
internal const val WAZE_SEARCH_X = WAZE_EXPAND_X - WAZE_BUTTON_GAP - WAZE_BUTTON

/** Lucide "search" on the 24-unit grid, like the other icons. */
private val SearchIcon: ImageVector = ImageVector.Builder("search", 24.dp, 24.dp, 24f, 24f).also { b ->
    Icons.IconBuilder(b).apply {
        circle(11f, 11f, 8f)
        path("m21 21-4.3-4.3")
    }
}.build()

/**
 * Waze search over the panel, the same style as the expand button and next to it: opens Waze full screen, where its
 * own "Where to?" search has room (Home puts it back in the panel, B11).
 */
@Composable
internal fun WazeSearchButton(onClick: () -> Unit, modifier: Modifier = Modifier) = WazeButton(SearchIcon, "Waze search", onClick, modifier)

/**
 * Waze full screen, in the panel's top-right corner (inset 24): the only other thing we draw over the map. It lives
 * with the panel, like search, so the pair never moves with a page change or the resume settle (the map doesn't).
 */
@Composable
internal fun WazeExpandButton(onClick: () -> Unit, modifier: Modifier = Modifier) = WazeButton(Icons.Expand, "Waze full screen", onClick, modifier)

/** A button over the map: 80 px, dark glass, a 34 px silver icon. It press-scales its own layer, never the panel's. */
@Composable
private fun WazeButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier) {
    Box(
        modifier
            .semantics { contentDescription = label }
            .tap(onClick = onClick)
            .size(WAZE_BUTTON.px)
            .background(Color(0xE00A0A0C), RoundedCornerShape(24.px)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, 34, LocalInk.current.silver)
    }
}
