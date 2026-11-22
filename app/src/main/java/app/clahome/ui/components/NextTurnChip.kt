package app.clahome.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.Maneuver
import app.clahome.core.NextTurn
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.LocalPageVisibilityScope
import app.clahome.ui.motion.MotionMode
import app.clahome.ui.motion.RollingText
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.fadeTo
import app.clahome.ui.motion.motionLayer
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import kotlin.math.roundToInt

/** What a tap on the next-turn chip does: back to Home, where the map is (provided by the UI root). */
val LocalNextTurnClick = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * Waze's next turn on the pages other than Home (REQUIREMENTS C3; DESIGN "Up next"): 88 tall, turn icon 40,
 * distance 36/700, street 22. Waze itself keeps navigating in the background; a tap goes back to the map on Home.
 *
 * Motion (docs/MOTION.md): when it appears on a page that is already on screen it fades in from 0.96 on smooth
 * ([appear]; with a page that is fading in it simply comes with the page). The distance rolls its changed digits
 * when it updates at most once a second for the same instruction; faster updates, a new instruction or a new unit
 * snap, so the number reads at once (the live-number rule). Use [NextTurnChipSlot] where the turn can go away, so the
 * chip also leaves softly.
 */
@Composable
fun NextTurnChip(turn: NextTurn, modifier: Modifier = Modifier, maxWidth: Int = 520, appear: Boolean = true) {
    val ink = LocalInk.current
    val onClick = LocalNextTurnClick.current
    val motion = LocalMotion.current
    val page = LocalPageVisibilityScope.current?.transition
    val arrives = remember {
        appear && motion.mode != MotionMode.NONE && (page == null || (page.currentState == EnterExitState.Visible && page.targetState == EnterExitState.Visible))
    }
    val shown = rememberMotionAnimatable(if (arrives) 0f else 1f)
    if (arrives) LaunchedEffect(Unit) { shown.fadeTo(1f, Springs.Smooth, motion) }
    val fromScale = if (motion.mode == MotionMode.FULL || motion.mode == MotionMode.MOVING) CHIP_ARRIVAL_SCALE else 1f
    val distance = rememberDistanceRoll(turn)
    Row(
        modifier
            .motionLayer(scale = { fromScale + (1f - fromScale) * shown.value })
            .motionLayer(alpha = { shown.value })
            .then(if (onClick != null) Modifier.semantics { contentDescription = "Show the map" }.tap(onClick = onClick) else Modifier)
            .widthIn(max = maxWidth.px)
            .height(88.px)
            .background(Tokens.Button, RoundedCornerShape(24.px))
            .padding(horizontal = 20.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(maneuverIcon(turn.maneuver), 40, ink.silver)
        Spacer(Modifier.width(18.px))
        // A snap starts a fresh RollingText (nothing to roll from); a slow update rolls the changed digits.
        key(distance.generation) { RollingText(turn.distanceLabel, style = text(36, FontWeight.Bold)) }
        turn.street?.takeIf { it.isNotBlank() }?.let { street ->
            Spacer(Modifier.width(16.px))
            BasicText(street, style = sub(22), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * The next-turn chip where the turn can come and go (null = not navigating), with what sits [below] it on the page.
 * When a turn starts, the chip and [below] move down together as one block, by the chip's height plus [gap] (px), and
 * the chip fades in, coming out from under the slot's top edge; when the turn ends the block moves back up and the
 * chip fades out under that edge, keeping the last turn on screen while it leaves. Smooth in, exit out. They never
 * overlap, and nothing below is remeasured or recomposed per frame: the movement is a placement offset read in the
 * placement phase. The slot takes its full height at once. [modifier] goes on the slot.
 */
@Composable
fun NextTurnChipSlot(
    turn: NextTurn?,
    modifier: Modifier = Modifier,
    chipModifier: Modifier = Modifier,
    maxWidth: Int = 520,
    gap: Int = 28,
    below: @Composable () -> Unit = {},
) {
    val motion = LocalMotion.current
    val last = remember { arrayOfNulls<NextTurn>(1) }
    val shownTurn = turn ?: last[0]
    SideEffect { if (turn != null) last[0] = turn }
    val visible = updateTransition(turn != null, label = "next-turn")
    // 0 = no chip, 1 = the chip in place. Drives the chip's fade and scale and the slide of what is below.
    val shown = visible.animateFloat(
        transitionSpec = { if (targetState) motion.fade(Springs.Smooth) else motion.fade(Springs.Exit) },
        label = "next-turn-shown",
    ) { if (it) 1f else 0f }
    // Reduce motion: the chip only crossfades, nothing moves.
    val travels = motion.mode == MotionMode.FULL || motion.mode == MotionMode.MOVING
    val gapPx = with(LocalDensity.current) { gap.px.roundToPx() }
    Layout(
        // The chip comes out from under the slot's top edge; the sides and the bottom are not clipped (focus rings).
        modifier = modifier.drawWithContent { clipRect(-OPEN, 0f, size.width + OPEN, size.height + OPEN) { this@drawWithContent.drawContent() } },
        content = {
            // Kept composed until the fade has finished: the transition's current state only turns false then.
            if (visible.currentState || visible.targetState) {
                shownTurn?.let {
                    NextTurnChip(
                        it,
                        chipModifier.motionLayer(alpha = { shown.value }),
                        maxWidth,
                        appear = false,
                    )
                }
            }
            Box(Modifier.layoutId(BELOW)) { below() }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minHeight = 0)
        // The chip is absent while there is no turn.
        val chip = measurables.firstOrNull { it.layoutId != BELOW }?.measure(loose)
        val content = measurables.first { it.layoutId == BELOW }.measure(loose)
        val chipHeight = chip?.height ?: 0
        val room = if (chipHeight > 0) chipHeight + gapPx else 0
        val width = maxOf(chip?.width ?: 0, content.width).coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = (room + content.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            val y = if (travels) (room * shown.value).roundToInt() else room
            chip?.placeRelative(0, y - room)
            content.placeRelative(0, y)
        }
    }
}

/**
 * The next-turn chip at the end of a page's title row (Phone, Settings, Spotify account), where the turn can come and
 * go (null = not navigating) and nothing else in the row moves. When a turn starts on a page already on screen the
 * chip fades in from 0.96 (alert timing, so it reads at once); when it ends the chip fades out at 0.96 on the exit
 * token, still showing the last turn. On a page that arrives with a turn, the chip simply comes with the page.
 */
@Composable
fun RowScope.NextTurnChipEnd(turn: NextTurn?, maxWidth: Int) {
    val motion = LocalMotion.current
    val last = remember { arrayOfNulls<NextTurn>(1) }
    val shownTurn = turn ?: last[0]
    SideEffect { if (turn != null) last[0] = turn }
    AnimatedVisibility(turn != null, enter = motion.scaleIn(from = CHIP_ARRIVAL_SCALE), exit = motion.scaleOut()) {
        shownTurn?.let { NextTurnChip(it, maxWidth = maxWidth, appear = false) }
    }
}

private const val BELOW = "below"

/** How far the slot's clip reaches past its sides and bottom: far enough to be no clip there. */
private const val OPEN = 10_000f

/** The chip appears from this scale (small and quiet, docs/MOTION.md). */
private const val CHIP_ARRIVAL_SCALE = 0.96f

/** Updates closer together than this are live numbers: they snap instead of rolling (docs/MOTION.md rule 9). */
internal const val LIVE_NUMBER_MS = 1_000L

/**
 * Does the distance roll from [previous] to [next]? Only for the same instruction (manoeuvre and street), in the same
 * unit, at least [LIVE_NUMBER_MS] after the last update. Anything else snaps. Pure.
 */
internal fun distanceRolls(previous: NextTurn, next: NextTurn): Boolean =
    previous.distanceLabel != next.distanceLabel &&
        previous.maneuver == next.maneuver &&
        previous.street == next.street &&
        unitOf(previous.distanceLabel) == unitOf(next.distanceLabel) &&
        next.updatedAtMs - previous.updatedAtMs >= LIVE_NUMBER_MS

private fun unitOf(label: String): String = label.filterNot { it.isDigit() || it == '.' || it == ',' || it.isWhitespace() }

/** Which distance text is on screen: a new [generation] means "snap" (a fresh text, nothing rolls). */
private class DistanceRoll {
    var last: NextTurn? = null
    var generation = 0
}

@Composable
private fun rememberDistanceRoll(turn: NextTurn): DistanceRoll {
    val roll = remember { DistanceRoll() }
    // Decided during composition, before the RollingText sees the new label, once per turn update. Plain fields: only
    // this composition reads them, right after.
    remember(turn) {
        val previous = roll.last
        if (previous != null && previous.distanceLabel != turn.distanceLabel && !distanceRolls(previous, turn)) roll.generation++
        roll.last = turn
        turn
    }
    return roll
}

/** A bare EXIT (no side in Waze's text) draws as a left-hand slip road: UK exits are on the left, never a right turn. */
internal fun maneuverIcon(m: Maneuver) = when (m) {
    Maneuver.LEFT, Maneuver.SHARP_LEFT -> Icons.TurnLeft
    Maneuver.SLIGHT_LEFT -> Icons.SlightLeft
    Maneuver.RIGHT, Maneuver.SHARP_RIGHT -> Icons.TurnRight
    Maneuver.SLIGHT_RIGHT -> Icons.SlightRight
    Maneuver.EXIT -> Icons.ExitLeft
    Maneuver.U_TURN -> Icons.UTurn
    Maneuver.ROUNDABOUT -> Icons.Roundabout
    Maneuver.ARRIVE -> Icons.Flag
    Maneuver.STRAIGHT, Maneuver.UNKNOWN -> Icons.Straight
}
