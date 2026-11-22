package app.clahome.ui.pages

import android.app.ActivityOptions
import android.os.Bundle
import android.view.View
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.NextTurn
import app.clahome.ui.AppCatalog
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.maneuverIcon
import app.clahome.ui.components.tap
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.rememberIosFlingBehavior
import app.clahome.ui.motion.rubberBand
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import kotlin.math.roundToInt

internal class AppTile(
    val label: String,
    val icon: ImageVector?,
    /**
     * Opens a full-screen app UI that is not a driving interface: locked while moving (A12, B17). Waze and
     * CarPlay are driving interfaces, so they stay allowed while moving (owner decision, A12/B12).
     */
    val fullScreen: Boolean,
    val available: Boolean = true,
    val hint: String? = null,
    /** The app's own launcher icon, for apps we have no line icon for. */
    val image: ImageBitmap? = null,
    /** On the Waze tile while navigating: the next turn (C3). */
    val nextTurn: NextTurn? = null,
    /** A short live status under the label while the tile is available, e.g. "Starting CarPlay…". */
    val status: String? = null,
    /**
     * For a tile that starts another app's activity: starts it with these ActivityOptions (null = none), so the app
     * window zooms up from the tile (docs/MOTION.md "Launch an app"). Tiles without it just run [onClick].
     */
    val onLaunch: ((Bundle?) -> Unit)? = null,
    val onClick: () -> Unit,
)

/** An Apps tile that starts an activity through [launch], zooming up from the tile when it can. */
internal fun launchTile(
    label: String,
    icon: ImageVector?,
    fullScreen: Boolean,
    available: Boolean = true,
    hint: String? = null,
    image: ImageBitmap? = null,
    launch: (Bundle?) -> Unit,
) = AppTile(label, icon, fullScreen, available, hint, image, onLaunch = launch) { launch(null) }

/**
 * The system's zoom-up for an app launched from a tile at [bounds] (px, in [view]'s coordinates; for Compose
 * content, `boundsInRoot` with the root view): ActivityOptions.makeScaleUpAnimation, as a bundle for startActivity.
 */
internal fun scaleUpOptions(view: View, bounds: Rect): Bundle =
    ActivityOptions.makeScaleUpAnimation(
        view,
        bounds.left.roundToInt(),
        bounds.top.roundToInt(),
        bounds.width.roundToInt().coerceAtLeast(1),
        bounds.height.roundToInt().coerceAtLeast(1),
    ).toBundle()

internal const val APPS_COLUMNS = 4

/** Room for the knob focus ring, which is drawn 6 px outside a tile. */
private const val RING = 6

/** Tile height: two rows fill the page; with more apps, three rows show and the grid scrolls. */
internal fun appTileHeight(count: Int): Int {
    val rows = (count + APPS_COLUMNS - 1) / APPS_COLUMNS
    return if (rows <= 2) (Tokens.USABLE_H - Tokens.GAP) / 2 else (Tokens.USABLE_H - 2 * Tokens.GAP) / 3
}

/**
 * The 6-row cap while moving (A12) applies to the list in the middle: the pinned tiles (with Mercedes) and the last tile
 * (our Settings, with Screen off) always stay, however many other apps are installed.
 */
internal fun cappedWhileMoving(all: List<AppTile>, max: Int = AppCatalog.MAX_TILES, pinned: Int = AppCatalog.PINNED_TILES): List<AppTile> {
    if (all.size <= max) return all
    val head = all.take(pinned)
    val last = all.last()
    val middle = all.subList(pinned.coerceAtMost(all.size - 1), all.size - 1).take((max - head.size - 1).coerceAtLeast(0))
    return head + middle + last
}

/**
 * Stable, unique grid keys: the label, with a suffix for a repeat (an owner app may share a label with another app or
 * with a fixed tile, and a lazy grid refuses duplicate keys).
 */
internal fun tileKeys(tiles: List<AppTile>): List<String> {
    val seen = HashMap<String, Int>()
    return tiles.map { t ->
        val n = seen.merge(t.label, 1, Int::plus)!!
        if (n == 1) t.label else "${t.label}#$n"
    }
}

/** A tile opens only if its app is there and, while moving, only if it isn't a full-screen app. */
internal fun AppTile.enabled(moving: Boolean) = available && !(moving && fullScreen)

/**
 * The Apps grid (DESIGN "Apps page"; which apps, in which order: AppCatalog). While moving, tiles that open
 * full-screen app UIs show a lock and don't open (Waze full screen and CarPlay are allowed: both are driving
 * interfaces; so is Mercedes, the car's original screen), and the grid is capped at 6 rows (A12).
 */
@Composable
internal fun AppsPage(all: List<AppTile>, moving: Boolean) {
    val focus = LocalKnobFocus.current
    val motion = LocalMotion.current
    val view = LocalView.current
    val tiles = if (moving) cappedWhileMoving(all) else all
    val keys = tileKeys(tiles)
    // Where each tile on screen is (unscaled), for the launch zoom: by grid key, kept while the tile is composed.
    val origins = remember { HashMap<String, LayoutCoordinates>() }
    val open = { i: Int ->
        val t = tiles[i]
        val launch = t.onLaunch
        if (launch == null) t.onClick() else launch(origins[keys[i]]?.takeIf { it.isAttached }?.let { scaleUpOptions(view, it.boundsInRoot()) })
    }
    BindKnobFocus(tiles.size, columns = APPS_COLUMNS) { i -> if (tiles[i].enabled(moving)) open(i) }
    val tileH = appTileHeight(tiles.size)
    val grid = rememberLazyGridState()
    // Every row is as tall, so a scroll distance is exact even to rows that aren't laid out yet.
    val stride = (tileH + Tokens.GAP).toFloat() // `px` is physical px
    // Keep the knob's selection on screen, gliding there on the snappy token.
    val focused = focus.index
    LaunchedEffect(focused) {
        if (focused < 0) return@LaunchedEffect
        val visible = grid.layoutInfo.visibleItemsInfo
        val first = visible.firstOrNull()?.index ?: 0
        val last = visible.lastOrNull { it.offset.y + it.size.height <= grid.layoutInfo.viewportEndOffset }?.index ?: first
        val row = focused / APPS_COLUMNS
        val topRow = when {
            // Scrolling up: the focused row becomes the top row. Down: it becomes the bottom of three.
            focused < first -> row
            focused > last -> (row - 2).coerceAtLeast(0)
            else -> return@LaunchedEffect
        }
        val now = grid.firstVisibleItemIndex / APPS_COLUMNS * stride + grid.firstVisibleItemScrollOffset
        grid.animateScrollBy(topRow * stride - now, motion.offset(Springs.Snappy))
    }
    val w = Tokens.CONTENT_W
    // The grid is 6 px larger on every side, with 6 px content padding, so knob focus rings aren't clipped.
    // In a Box: the page root gets tight full-screen constraints, which would override the grid's size.
    Box(Modifier.fillMaxSize()) {
        // iOS scrolling (docs/MOTION.md "Lists and grids"): 1:1 drag, iOS deceleration, rubber-band edges.
        LazyVerticalGrid(
            columns = GridCells.Fixed(APPS_COLUMNS),
            state = grid,
            modifier = Modifier
                .offset((Tokens.CONTENT_X - RING).px, (Tokens.PAD - RING).px)
                .size((w + 2 * RING).px, (Tokens.USABLE_H + 2 * RING).px)
                .rubberBand(),
            contentPadding = PaddingValues(RING.px),
            horizontalArrangement = Arrangement.spacedBy(Tokens.GAP.px),
            verticalArrangement = Arrangement.spacedBy(Tokens.GAP.px),
            flingBehavior = rememberIosFlingBehavior(),
        ) {
            itemsIndexed(tiles, key = { i, _ -> keys[i] }) { i, t ->
                val key = keys[i]
                DisposableEffect(key) { onDispose { origins.remove(key) } }
                Tile(
                    t,
                    t.enabled(moving),
                    locked = moving && t.fullScreen && t.available,
                    focused = focus.isFocused(i),
                    Modifier.fillMaxWidth().height(tileH.px).onPlaced { origins[key] = it },
                    onClick = { open(i) },
                )
            }
        }
    }
}

@Composable
private fun Tile(t: AppTile, enabled: Boolean, locked: Boolean, focused: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val ink = LocalInk.current
    Box(modifier.tap(enabled, onClick = onClick).focusRing(focused, 28)) {
        ClaCard(Modifier.fillMaxSize(), padding = 20) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                val alpha = if (enabled) 1f else 0.35f
                val turn = t.nextTurn
                when {
                    turn != null -> Icon(maneuverIcon(turn.maneuver), 88, ink.silver)
                    t.icon != null -> Icon(t.icon, 96, ink.silver.copy(alpha = alpha))
                    t.image != null -> AppIconPlate(t.image, alpha)
                    else -> Icon(Icons.Apps, 96, ink.silver.copy(alpha = alpha))
                }
                Spacer(Modifier.height(16.px))
                if (turn != null) {
                    // Still labelled, so the driver finds Waze while it navigates (B17); the turn goes underneath.
                    BasicText(t.label, style = text(24, FontWeight.SemiBold))
                    Spacer(Modifier.height(4.px))
                    val line = listOfNotNull(turn.distanceLabel, turn.street?.takeIf { it.isNotBlank() }).joinToString(" · ")
                    BasicText(line, style = sub(22), maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    BasicText(
                        t.label,
                        style = text(24, FontWeight.SemiBold, color = if (enabled) ink.primary else Tokens.Sub).copy(textAlign = TextAlign.Center),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val hint = when {
                        !t.available -> t.hint
                        locked -> "Available when parked"
                        else -> t.status
                    }
                    if (hint != null) {
                        Spacer(Modifier.height(6.px))
                        BasicText(hint, style = sub(20), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (locked) {
                Box(Modifier.align(Alignment.TopEnd).size(56.px).background(Tokens.Button, RoundedCornerShape(18.px)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Lock, 28, ink.silver)
                }
            }
        }
    }
}

/** Plate behind an owner-installed app's own icon: the same size, shape and surface for every app (AppCatalog.iconBitmap). */
internal const val APP_PLATE_PX = 96
private const val APP_PLATE_RADIUS = 26

@Composable
private fun AppIconPlate(image: ImageBitmap, alpha: Float) {
    val shape = RoundedCornerShape(APP_PLATE_RADIUS.px)
    Box(
        Modifier
            .size(APP_PLATE_PX.px)
            .clip(shape)
            .background(Tokens.Button, shape)
            .border(1.px, Tokens.CardBorder, shape),
    ) {
        Image(image, null, Modifier.fillMaxSize(), alpha = alpha)
    }
}
