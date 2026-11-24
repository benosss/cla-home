package app.clahome.ui

import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.clahome.core.DrivingState
import app.clahome.core.MediaState
import app.clahome.core.Page
import app.clahome.core.QueueItem
import app.clahome.core.Samples
import app.clahome.media.picks.Pick
import app.clahome.media.picks.PickList
import app.clahome.media.picks.PickTab
import app.clahome.ui.home.ELLIPSIS
import app.clahome.ui.home.IDLE_SUBTITLE
import app.clahome.ui.home.IDLE_TITLE
import app.clahome.ui.home.NOTHING_PLAYING_COLORS
import app.clahome.ui.home.OPEN_PREFIX
import app.clahome.ui.home.PLAY_PREFIX
import app.clahome.ui.home.SIGN_IN_BUTTON
import app.clahome.ui.home.SIGN_IN_PARKED
import app.clahome.ui.home.SIGN_IN_TEXT
import app.clahome.ui.home.emptyText
import app.clahome.ui.home.glowColors
import app.clahome.ui.home.queueHasItems
import app.clahome.ui.home.shownTab
import app.clahome.ui.home.tabsFor
import app.clahome.ui.home.wrapTitle
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * The Home music card V1 (round 3 spec sections 5 and 6): the chip switcher's default and memory, each list state,
 * cover taps, the moving case (no lock for chips and covers, owner decision 2026-11-21), the title wrap rule and the
 * grey glow with nothing playing. Rendered through the real UI from [FakeServices] and [FakeMusicPicks].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MusicCardTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices
    private val picks get() = fake.picks

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        val app = RuntimeEnvironment.getApplication()
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        fake = FakeServices(app)
        fake.mediaState.value = playing()
    }

    private fun playing(queue: List<QueueItem> = listOf(QueueItem("Night Drive", "Lumen Coast", id = 21))): MediaState =
        fake.mediaState.value!!.copy(title = "Ocean Static", artist = "Tidewater", queue = queue)

    private fun show(page: Page = Page.HOME) {
        fake.navigator.navigate(page)
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { WALL_MS }) {
                UiModule.Root(fake)
            }
        }
        compose.waitForIdle()
    }

    private fun chip(label: String) = compose.onNode(hasText(label) and hasSelectable())

    private fun hasSelectable() = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)

    private fun cover(title: String) = compose.onNodeWithContentDescription("$PLAY_PREFIX$title")

    /** A Playlists cover: a tap opens it on the Media page. */
    private fun playlist(title: String) = compose.onNodeWithContentDescription("$OPEN_PREFIX$title")

    private fun covers() = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("cover") { n ->
        n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith(PLAY_PREFIX) || it.startsWith(OPEN_PREFIX) } == true
    })

    private fun moving() {
        fake.drivingState.value = DrivingState(speedKmh = 64, moving = true)
    }

    // ---- Pure rules ----

    @Test
    fun theDefaultChipIsUpNextWithAQueueElseRecentAndTheOwnersPickWins() {
        assertEquals(PickTab.UP_NEXT, shownTab(picked = null, playing = true, queueHasItems = true))
        assertEquals(PickTab.RECENT, shownTab(picked = null, playing = true, queueHasItems = false))
        assertEquals("the owner's pick wins", PickTab.RECENT, shownTab(PickTab.RECENT, playing = true, queueHasItems = true))
        assertEquals(PickTab.UP_NEXT, shownTab(PickTab.UP_NEXT, playing = true, queueHasItems = false))
        assertEquals(PickTab.PLAYLISTS, shownTab(PickTab.PLAYLISTS, playing = true, queueHasItems = true))
        // Nothing playing: Recent unless Playlists was picked; there is no Up next chip.
        assertEquals(PickTab.RECENT, shownTab(null, playing = false, queueHasItems = false))
        assertEquals(PickTab.RECENT, shownTab(PickTab.UP_NEXT, playing = false, queueHasItems = false))
        assertEquals(PickTab.PLAYLISTS, shownTab(PickTab.PLAYLISTS, playing = false, queueHasItems = false))
        assertEquals(listOf(PickTab.UP_NEXT, PickTab.RECENT, PickTab.PLAYLISTS), tabsFor(playing = true))
        assertEquals(listOf(PickTab.RECENT, PickTab.PLAYLISTS), tabsFor(playing = false))
    }

    @Test
    fun theQueueCountsOnceThePicksHaveAnsweredElseTheSessionQueue() {
        val withQueue = playing()
        val noQueue = playing(queue = emptyList())
        assertTrue(queueHasItems(PickList.Ready(FakeMusicPicks.UP_NEXT), noQueue))
        assertFalse(queueHasItems(PickList.Ready(emptyList()), withQueue))
        assertFalse(queueHasItems(PickList.Empty, withQueue))
        assertTrue(queueHasItems(PickList.Loading, withQueue))
        assertFalse(queueHasItems(PickList.Loading, noQueue))
        assertFalse(queueHasItems(PickList.Loading, null))
    }

    @Test
    fun titlesWrapAtWordBoundariesInTwoLinesAndNeverSplitAWord() {
        val fits = { s: String -> s.length <= 10 }
        assertEquals(listOf("Low Sun"), wrapTitle("Low Sun", 2, fits))
        assertEquals(listOf("Paper", "Moons"), wrapTitle("Paper Moons", 2, fits))
        assertEquals(listOf("Night", "Drive"), wrapTitle("  Night \n Drive ", 2, fits))
        // The last line ends after the last whole word that fits, with an ellipsis.
        assertEquals(listOf("Somewhere", "Between…"), wrapTitle("Somewhere Between the Harbour Lights", 2, fits))
        assertEquals(listOf("When the", "Waves…"), wrapTitle("When the Waves Break", 2, fits))
        // A word too long for a line is never split across lines: that line takes the rest and is ellipsized.
        assertEquals(listOf("Kaleidoscopically Bright"), wrapTitle("Kaleidoscopically Bright", 2, fits))
        assertEquals(listOf("Blue", "Kaleidoscopically"), wrapTitle("Blue Kaleidoscopically", 2, fits))
        assertEquals(listOf("A short", "one"), wrapTitle("A short one", 2, fits))
        assertEquals(emptyList<String>(), wrapTitle("   ", 2, fits))
        assertEquals(listOf("Paper Moons"), wrapTitle("Paper Moons", 1) { it.length <= 11 })
        assertEquals(listOf("Paper…"), wrapTitle("Paper Moons", 1) { it.length <= 8 })

        // Whatever the width: at most two lines of the title's own whole words, in order; every line fits unless it
        // starts with a word too wide for the line (with its ellipsis); an ellipsis only ever follows a whole word.
        val title = "When the Waves Break Over Northbound Piers"
        for (width in 1..45) {
            val fitsWidth = { s: String -> s.length <= width }
            val lines = wrapTitle(title, 2, fitsWidth)
            assertTrue(lines.size in 1..2)
            val shown = lines.joinToString(" ").removeSuffix(ELLIPSIS)
            assertTrue("whole words at width $width: $lines", title == shown || title.startsWith("$shown "))
            for (line in lines) {
                val firstWord = line.removeSuffix(ELLIPSIS).substringBefore(' ')
                if (fitsWidth(firstWord + ELLIPSIS)) assertTrue("'$line' fits at width $width", fitsWidth(line))
            }
        }
    }

    @Test
    fun nothingPlayingTurnsTheGlowGrey() {
        assertEquals(Color(0xFF4A4F5A), glowColors(null).glow1)
        assertEquals(Color(0xFF353943), glowColors(null).glow2)
        assertEquals(NOTHING_PLAYING_COLORS, glowColors(null))
        assertEquals(Samples.media.colors, glowColors(Samples.media))
    }

    // ---- Chips ----

    @Test
    fun withAQueueUpNextIsShownFirst() {
        show()
        chip("Up next").assertIsSelected()
        chip("Recent").assertIsNotSelected()
        chip("Playlists").assertIsNotSelected()
        cover("Night Drive").assertExists()
        covers().assertCountEquals(4)
        assertEquals(listOf(PickTab.UP_NEXT), picks.refreshed)
        // No source label any more (spec 5).
        compose.onAllNodesWithText("Spotify").assertCountEquals(0)
    }

    @Test
    fun withoutAQueueRecentIsShownFirst() {
        fake.mediaState.value = playing(queue = emptyList())
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Empty
        show()
        chip("Recent").assertIsSelected()
        chip("Up next").assertIsNotSelected()
        cover("Glass House").assertExists()
        // The whole list is there, scrolling sideways (owner 2026-11-24), four on screen at first.
        covers().assertCountEquals(6)
    }

    @Test
    fun aChipSwitchesTheListAndRefreshesIt() {
        show()
        chip("Playlists").performClick()
        compose.waitForIdle()
        chip("Playlists").assertIsSelected()
        chip("Up next").assertIsNotSelected()
        playlist("Drive Home").assertExists()
        compose.onAllNodesWithContentDescription("${PLAY_PREFIX}Night Drive").assertCountEquals(0)
        compose.onNodeWithText("38 songs", useUnmergedTree = true).assertExists()
        chip("Recent").performClick()
        compose.waitForIdle()
        cover("Glass House").assertExists()
        assertEquals(listOf(PickTab.UP_NEXT, PickTab.PLAYLISTS, PickTab.RECENT), picks.refreshed)
    }

    @Test
    fun thePickedChipSurvivesAPageChange() {
        show()
        chip("Recent").performClick()
        compose.waitForIdle()
        fake.navigator.navigate(Page.MEDIA)
        compose.waitForIdle()
        fake.navigator.navigate(Page.HOME)
        compose.waitForIdle()
        chip("Recent").assertIsSelected()
        chip("Up next").assertIsNotSelected()
    }

    // ---- Covers ----

    @Test
    fun tappingAnUpNextOrRecentCoverPlaysItOnHome() {
        show()
        cover("Coastline").performClick()
        compose.waitForIdle()
        assertEquals(listOf(FakeMusicPicks.UP_NEXT[1]), picks.played)
        chip("Recent").performClick()
        compose.waitForIdle()
        cover("Low Sun").performClick()
        compose.waitForIdle()
        assertEquals(FakeMusicPicks.RECENT[1], picks.played.last())
        assertEquals("staying on Home", Page.HOME, fake.navigator.page.value)
        // The card itself sends nothing to the media session: the picks play it.
        assertTrue(fake.mediaCommands.isEmpty())
    }

    @Test
    fun tappingAPlaylistCoverOpensItOnTheMediaPageWithoutPlaying() {
        // Owner, 2026-11-23: only the Playlists covers open the Media page; nothing plays until a song or Play.
        show()
        chip("Playlists").performClick()
        compose.waitForIdle()
        playlist("Road Mix").performClick()
        compose.waitForIdle()
        assertEquals(Page.MEDIA, fake.navigator.page.value)
        assertTrue(picks.played.isEmpty())
        assertTrue(picks.contextPlays.isEmpty())
        compose.onNodeWithText("Road Mix").assertExists() // the header (its songs are still loading)
        compose.onNodeWithContentDescription("Now playing").assertExists()
    }

    @Test
    fun whileMovingTheChipsAndCoversStayLive() {
        // Owner decision 2026-11-21: the passenger may switch chips and tap covers while the car moves.
        moving()
        show()
        chip("Recent").performClick()
        compose.waitForIdle()
        chip("Recent").assertIsSelected()
        cover("Low Sun").performClick()
        compose.waitForIdle()
        assertEquals(listOf(FakeMusicPicks.RECENT[1]), picks.played)
    }

    @Test
    fun coversAreAskedForAtTheirDrawnSize() {
        show()
        assertEquals(116, picks.coverSizes["fake://q21"])
        fake.mediaState.value = null
        compose.waitForIdle()
        assertEquals(136, picks.coverSizes["fake://glasshouse"])
    }

    // ---- List states ----

    @Test
    fun loadingShowsPlaceholdersNotCovers() {
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Loading
        show()
        chip("Up next").assertIsSelected()
        covers().assertCountEquals(0)
        compose.onAllNodesWithText(SIGN_IN_TEXT).assertCountEquals(0)
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Ready(FakeMusicPicks.UP_NEXT)
        compose.waitForIdle()
        covers().assertCountEquals(4)
        // A fresh copy of a ready list redraws in place with the new items.
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Ready(FakeMusicPicks.UP_NEXT.drop(1))
        compose.waitForIdle()
        covers().assertCountEquals(3)
        compose.onAllNodesWithContentDescription("${PLAY_PREFIX}Night Drive").assertCountEquals(0)
    }

    @Test
    fun aStaleListLooksTheSame() {
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Ready(FakeMusicPicks.UP_NEXT, stale = true)
        show()
        covers().assertCountEquals(4)
        cover("Paper Moons").performClick()
        compose.waitForIdle()
        assertEquals(listOf(FakeMusicPicks.UP_NEXT[3]), picks.played)
    }

    @Test
    fun anEmptyListSaysSoInOneLine() {
        picks.lists.getValue(PickTab.PLAYLISTS).value = PickList.Empty
        show()
        chip("Playlists").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(emptyText(PickTab.PLAYLISTS)).assertExists()
        covers().assertCountEquals(0)
        // A ready list with nothing in it reads the same.
        picks.lists.getValue(PickTab.PLAYLISTS).value = PickList.Ready(emptyList())
        compose.waitForIdle()
        compose.onNodeWithText(emptyText(PickTab.PLAYLISTS)).assertExists()
    }

    @Test
    fun aListThatNeedsSignInOffersTheSignInFlow() {
        picks.lists.getValue(PickTab.RECENT).value = PickList.NeedsSignIn
        show()
        chip("Recent").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(SIGN_IN_TEXT).assertExists()
        compose.onNodeWithText(SIGN_IN_BUTTON).performClick()
        compose.waitForIdle()
        assertEquals(1, picks.signIns)
    }

    @Test
    fun signInWaitsForParkedButTheChipsDoNot() {
        // The sign-in screen has a keyboard: A12 still applies to it (only the chips and covers are exempt).
        picks.lists.getValue(PickTab.RECENT).value = PickList.NeedsSignIn
        moving()
        show()
        chip("Recent").performClick()
        compose.waitForIdle()
        chip("Recent").assertIsSelected()
        compose.onNodeWithText(SIGN_IN_PARKED).performClick()
        compose.waitForIdle()
        assertEquals(0, picks.signIns)
    }

    // ---- Nothing playing ----

    @Test
    fun nothingPlayingOffersRecentAndPlaylistsWithSixCovers() {
        fake.mediaState.value = null
        show()
        compose.onNodeWithText(IDLE_TITLE).assertExists()
        compose.onNodeWithText(IDLE_SUBTITLE).assertExists()
        compose.onAllNodes(hasText("Up next") and hasSelectable()).assertCountEquals(0)
        chip("Recent").assertIsSelected()
        covers().assertCountEquals(6)
        cover("Undertow").performClick()
        compose.waitForIdle()
        assertEquals(listOf(FakeMusicPicks.RECENT[5]), picks.played)
        chip("Playlists").performClick()
        compose.waitForIdle()
        covers().assertCountEquals(4) // four playlists: the last two slots stay empty
    }

    @Test
    fun nothingPlayingLocksOnlyTheAppButtonsWhileMoving() {
        fake.mediaState.value = null
        moving()
        show()
        compose.onNode(hasContentDescription("Open Spotify")).performClick()
        compose.onNode(hasContentDescription("Open YT Music")).performClick()
        compose.waitForIdle()
        assertTrue(fake.mediaCommands.isEmpty())
        cover("Glass House").performClick()
        compose.waitForIdle()
        assertEquals(listOf(FakeMusicPicks.RECENT[0]), picks.played)
    }

    @Test
    fun nothingPlayingAppButtonsOpenTheAppsWhenParked() {
        fake.mediaState.value = null
        show()
        compose.onNode(hasContentDescription("Open Spotify")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("open:${app.clahome.core.Packages.SPOTIFY}"), fake.mediaCommands)
    }

    // ---- Title wrap in the real layout ----

    @Test
    fun coverTitlesAreWholeWordsInAtMostTwoLines() {
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Ready(FakeMusicPicks.LONG_TITLES)
        show()
        for (pick in FakeMusicPicks.LONG_TITLES) {
            val texts = cover(pick.title).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
            // The title's lines, then the subtitle.
            val lines = texts.dropLast(1)
            assertEquals(pick.subtitle, texts.last())
            assertTrue("${pick.title}: ${lines.size} lines", lines.size in 1..2)
            // Whole words, in order; a title cut short ends after a whole word, with an ellipsis.
            val shown = lines.joinToString(" ").removeSuffix(ELLIPSIS)
            assertTrue("${pick.title}: $lines", pick.title == shown || pick.title.startsWith("$shown "))
        }
        val long = cover("When the Waves Break Over Northbound Piers").fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        assertEquals("a long title uses both lines", 3, long.size)
        // One word too wide for the 116 px cover: a single ellipsized line, never split in two.
        val word = cover("Kaleidoscopically").fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        assertEquals(listOf("Kaleidoscopically", "Velvet Static"), word)
    }

    @Test
    fun aFirstWordWiderThanTheCoverStepsTheSizeDownInsteadOfCuttingTheWord() {
        // Real text measurement (native graphics): at 22 px semibold "Somewhere" is wider than the 116 px cover.
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Ready(FakeMusicPicks.LONG_TITLES)
        show()
        val texts = cover("Somewhere Between the Harbour Lights").fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        assertEquals(listOf("Somewhere", "Between$ELLIPSIS", "Lumen Coast"), texts)
        for (line in listOf("Somewhere", "Between$ELLIPSIS")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNode(hasText(line), useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            val layout = layouts.single()
            assertFalse("'$line' is drawn whole, not cut inside a word", layout.isLineEllipsized(0) || layout.hasVisualOverflow)
        }
    }

    @Test
    fun aRenumberedUpNextItemDrawsItsOwnArtNotThePreviousSongs() {
        // Session apps renumber queue ids on a skip: id 21 was "Night Drive", now it is "Coastline" with other art.
        val before = Pick("queue:21:a1", "Night Drive", "Lumen Coast", "fake://q21", Pick.Kind.QUEUE_ITEM, queueId = 21)
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Ready(listOf(before))
        show()
        compose.waitUntil(5_000) { "fake://q21" in picks.coverSizes }
        picks.coverSizes.clear()
        val after = Pick("queue:21:b2", "Coastline", "Harbour Kids", "fake://q22", Pick.Kind.QUEUE_ITEM, queueId = 21)
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Ready(listOf(after))
        compose.waitForIdle()
        cover("Coastline").assertExists()
        compose.waitUntil(5_000) { "fake://q22" in picks.coverSizes }
        assertFalse("the old art isn't asked for again", "fake://q21" in picks.coverSizes)
    }

    private companion object {
        const val WALL_MS = 1_795_194_300_000L - 4_980_000L // Friday 20 November 2026, 15:42 London time
    }
}
