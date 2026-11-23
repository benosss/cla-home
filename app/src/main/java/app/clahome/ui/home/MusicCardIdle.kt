package app.clahome.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.Packages
import app.clahome.media.picks.MusicPicks
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import app.clahome.ui.components.tap

/*
 * The music card with nothing playing (round 3 spec section 6): "Nothing playing" over "Tap a cover to play", the
 * Spotify and YouTube Music buttons top right, the Recent and Playlists chips (no Up next without a queue) and six
 * big covers, 136 px, in a 3 x 2 grid with a play badge each. A plain card (no song tint); the room's glow turns
 * neutral grey ([glowColors]).
 */

/** Six covers of 136 px: 3 per row, 2 rows. */
private const val IDLE_COVER = 136
private const val IDLE_COLUMNS = 3
private const val IDLE_ROWS = 2

/**
 * Bottom padding of the idle card, under the spec's 28 so two rows of covers keep their full two-line title boxes
 * (every title reserves 2 lines, so a row's subtitles line up): header 80 + 14 + chips 60 + 16 + 2 x 222 + 12 = 626 px
 * of the 672 - 28 - 18 = 626 inside. The last subtitle's own line box leaves a few px under its text.
 */
private const val IDLE_PAD_BOTTOM = 18

@Composable
internal fun IdleMusicCard(m: HomeModel, a: HomeActions, picks: MusicPicks?, memory: MusicCardMemory, modifier: Modifier) {
    val shape = RoundedCornerShape(28.px)
    Column(
        modifier
            .background(Tokens.Card, shape)
            .border(1.px, Tokens.CardBorder, shape)
            .padding(PaddingValues(start = CARD_PAD.px, top = CARD_PAD.px, end = CARD_PAD.px, bottom = IDLE_PAD_BOTTOM.px)),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                BasicText(IDLE_TITLE, style = text(32, FontWeight.SemiBold), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.px))
                BasicText(
                    if (picks != null) IDLE_SUBTITLE else IDLE_SUBTITLE_NO_PICKS,
                    style = sub(22),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.px))
            // These open the apps full screen: only when parked (A12). The covers below stay live while moving.
            AppLogoButton("Spotify", Tokens.SpotifyGreen, Icons.Spotify, Tokens.OnMetal, 40, locked = m.moving) { a.openApp(Packages.SPOTIFY) }
            Spacer(Modifier.width(12.px))
            AppLogoButton("YT Music", Tokens.YtMusicRed, Icons.Play, Color.White, 18, locked = m.moving) { a.openApp(Packages.YT_MUSIC) }
        }
        if (picks != null) {
            Spacer(Modifier.height(14.px))
            PicksArea(
                picks = picks,
                tabs = tabsFor(playing = false),
                shown = shownTab(memory.picked, playing = false, queueHasItems = false),
                onPick = { memory.picked = it },
                coverSize = IDLE_COVER,
                columns = IDLE_COLUMNS,
                rows = IDLE_ROWS,
                gapToCovers = 16,
                memory = memory,
                night = m.night,
                moving = m.moving,
                playBadge = true,
                modifier = Modifier.fillMaxWidth().weight(1f),
                onOpenPlaylist = a.openPlaylist,
            )
        }
    }
}

internal const val IDLE_TITLE = "Nothing playing"
internal const val IDLE_SUBTITLE = "Tap a cover to play"

/** Before the picks are wired there are no covers to tap. */
internal const val IDLE_SUBTITLE_NO_PICKS = "Start music on the unit or your phone"

/**
 * An app's button: 80 x 80, radius 24, the app's round logo. Locked while moving (A12: full app screens only when
 * parked): no button surface, dimmed, with a small lock, so it doesn't invite a tap that does nothing.
 */
@Composable
private fun AppLogoButton(
    label: String,
    brand: Color,
    glyph: ImageVector,
    glyphTint: Color,
    glyphSize: Int,
    locked: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(24.px)
    val ink = LocalInk.current
    Box(
        Modifier
            .semantics { contentDescription = "Open $label" }
            .tap(enabled = !locked, onClick = onClick)
            .size(80.px)
            .then(
                if (locked) Modifier.graphicsLayer { alpha = LOCKED_ALPHA }
                else Modifier.background(Tokens.Button, shape).border(1.px, Tokens.CardBorder, shape),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(40.px).background(brand, CircleShape), contentAlignment = Alignment.Center) {
            Icon(glyph, glyphSize, glyphTint)
        }
        if (locked) {
            Box(Modifier.fillMaxSize().padding(6.px), contentAlignment = Alignment.BottomEnd) {
                Icon(Icons.Lock, 20, ink.silver)
            }
        }
    }
}
