package app.clahome.ui

import androidx.compose.animation.ContentTransform
import app.clahome.core.Page
import app.clahome.ui.motion.MotionPolicy
import kotlin.math.sign

/**
 * How one page hands over to the next (docs/MOTION.md "Page change"). Pages on the rail shift along it: going down
 * the rail (Home towards Apps) the new page rises, going up it drops. A page and the pages under it (Apps, its
 * Settings, Settings' Spotify account) push: deeper comes in from the right, back comes in from the left.
 */
internal enum class PageMove { SHIFT, PUSH, FADE }

/** [move] with [direction] +1 (down the rail / deeper), -1 (up the rail / back) or 0. */
internal data class PageChange(val move: PageMove, val direction: Int)

internal fun pageChange(from: Page, to: Page): PageChange {
    if (from == to) return PageChange(PageMove.FADE, 0)
    val fromRail = NavigatorImpl.railPageOf(from)
    val toRail = NavigatorImpl.railPageOf(to)
    if (fromRail == toRail) return PageChange(PageMove.PUSH, (depth(to) - depth(from)).sign)
    return PageChange(PageMove.SHIFT, (Page.rail.indexOf(toRail) - Page.rail.indexOf(fromRail)).sign)
}

/** The transition for [from] to [to] under [motion]: 24 px shift, 120 px push, or (moving, reduce motion) a crossfade. */
internal fun pageTransition(from: Page, to: Page, motion: MotionPolicy): ContentTransform {
    val c = pageChange(from, to)
    return when (c.move) {
        PageMove.SHIFT -> motion.pageShift(c.direction)
        PageMove.PUSH -> motion.push(c.direction)
        PageMove.FADE -> motion.fadeThrough()
    }
}

/** How many steps up to Home: Home 0, the rail pages 1, Settings 2, the Spotify account 3. */
private fun depth(page: Page): Int = generateSequence(page) { NavigatorImpl.parentOf(it) }.count() - 1
