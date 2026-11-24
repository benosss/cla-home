package app.clahome.ui

import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.clahome.core.DrivingState
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.QueueItem
import app.clahome.core.UiAction
import app.clahome.media.picks.CollectionState
import app.clahome.media.picks.PlayingContext
import app.clahome.ui.home.OPEN_PREFIX
import app.clahome.ui.home.SIGN_IN_BUTTON
import app.clahome.ui.home.SIGN_IN_TEXT
import app.clahome.ui.pages.BACK_TO_NOW_PLAYING
import app.clahome.ui.pages.FROM_PREFIX
import app.clahome.ui.pages.LIBRARY_LABEL
import app.clahome.ui.pages.PLAY_ALL
import app.clahome.ui.pages.SHUFFLE_ALL
import app.clahome.ui.pages.unavailableText
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import org.junit.Assert.assertEquals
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
 * The Media page v4 (docs/mocks/media-v4): a Home playlist cover opens the playlist, songs play in their context, the
 * knob walks the songs, Back and the rail return to Now playing, signed out and moving. Fictional data ([FakeMusicPicks]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaPageTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices
    private val picks get() = fake.picks
    private val driveHome = FakeMusicPicks.DRIVE_HOME.uri

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        val app = RuntimeEnvironment.getApplication()
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        fake = FakeServices(app)
        // Slow Burn plays from Drive Home: the third song of the list.
        fake.mediaState.value = fake.mediaState.value!!.copy(
            appPackage = Packages.SPOTIFY,
            appLabel = "Spotify",
            title = "Slow Burn",
            artist = "Amber Fields",
            queue = listOf(QueueItem("Harbour Lights", "Tidewater", id = 31)),
        )
        picks.playingContext.value = PlayingContext(driveHome, "spotify:track:s2", "Slow Burn")
    }

    private fun show(page: Page) {
        fake.navigator.navigate(page)
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { 1_795_189_320_000L }) {
                UiModule.Root(fake)
            }
        }
        compose.waitForIdle()
    }

    private fun knob(vararg actions: UiAction) = actions.forEach {
        fake.uiActions.tryEmit(it)
        compose.waitForIdle()
    }

    private fun page() = fake.navigator.page.value

    private fun playlistOpen() = compose.onAllNodesWithContentDescription(BACK_TO_NOW_PLAYING).fetchSemanticsNodes().isNotEmpty()

    /** Home, Playlists chip, Drive Home's cover. */
    private fun openDriveHomeFromHome() {
        show(Page.HOME)
        compose.onNodeWithText("Playlists").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("${OPEN_PREFIX}Drive Home").performClick()
        compose.waitForIdle()
    }

    @Test
    fun aPlaylistCoverOnHomeOpensThePlaylistAtThePlayingSongAndPlaysNothing() {
        openDriveHomeFromHome()
        assertEquals(Page.MEDIA, page())
        assertTrue(playlistOpen())
        compose.onNodeWithText("PLAYLIST").assertExists()
        compose.onNodeWithText("Velvet Static, Tidewater and more · 38 songs", substring = true).assertExists()
        assertTrue(picks.played.isEmpty())
        assertTrue(picks.contextPlays.isEmpty())
        assertTrue(fake.mediaCommands.isEmpty())
        // The knob is in the list: a first push (no ring after a touch) shows the ring on the playing song (Slow Burn,
        // the third), the next plays it in Drive Home.
        knob(UiAction.Activate)
        assertTrue(picks.contextPlays.isEmpty())
        knob(UiAction.Activate)
        assertEquals(listOf(Triple(driveHome, "spotify:track:s2", null)), picks.contextPlays)
    }

    @Test
    fun aPlaylistWithoutThePlayingSongOpensAtTheTop() {
        fake.mediaState.value = fake.mediaState.value!!.copy(title = "Not In This List")
        picks.playingContext.value = null
        openDriveHomeFromHome()
        compose.onNodeWithText("Coastline").assertExists() // song 1, top left
        knob(UiAction.FocusNext, UiAction.Activate)
        assertEquals("spotify:track:s0", picks.contextPlays.single().second)
    }

    @Test
    fun aSongRowPlaysInItsPlaylistAndThePillAndShuffleToo() {
        openDriveHomeFromHome()
        compose.onNodeWithContentDescription("Play Salt Air").performClick()
        compose.waitForIdle()
        assertEquals(Triple(driveHome, "spotify:track:s5", null), picks.contextPlays.last())
        compose.onNodeWithContentDescription(PLAY_ALL).performClick()
        compose.waitForIdle()
        assertEquals(Triple(driveHome, null, false), picks.contextPlays.last())
        compose.onNodeWithContentDescription(SHUFFLE_ALL).performClick()
        compose.waitForIdle()
        val shuffled = picks.contextPlays.last()
        assertEquals(driveHome, shuffled.first)
        assertEquals(true, shuffled.third)
        assertTrue(shuffled.second!!.startsWith("spotify:track:s"))
        assertEquals("nothing went to the session or opened an app", emptyList<String>(), fake.mediaCommands)
    }

    @Test
    fun theKnobWalksTheSongsByNumberAndBackReturnsToNowPlaying() {
        openDriveHomeFromHome()
        // The first click shows the ring on Slow Burn (3), two more reach song 5; a push plays it.
        knob(UiAction.FocusNext, UiAction.FocusNext, UiAction.FocusNext, UiAction.Activate)
        assertEquals("spotify:track:s4", picks.contextPlays.last().second)
        // Past the left column's fifth song the ring moves on to the right column's first (6).
        knob(UiAction.FocusNext, UiAction.Activate)
        assertEquals("spotify:track:s5", picks.contextPlays.last().second)
        // Back: Now playing, the ring on Drive Home's row of the Playlists; a push opens it again.
        knob(UiAction.Back)
        assertEquals(Page.MEDIA, page())
        assertTrue(!playlistOpen())
        knob(UiAction.Activate)
        assertTrue(playlistOpen())
        // Opened by the knob: the ring is already on Slow Burn.
        knob(UiAction.Activate)
        assertEquals("spotify:track:s2", picks.contextPlays.last().second)
        // Back twice leaves the page level; a third Back goes Home, as on every page.
        knob(UiAction.Back, UiAction.Back)
        assertEquals(Page.MEDIA, page())
        // At tab level a push enters the page again (owner 2026-11-24), never toggling the music.
        knob(UiAction.Activate)
        assertTrue("tab level: the push enters the page", fake.mediaCommands.isEmpty())
        knob(UiAction.Back, UiAction.Back)
        assertEquals(Page.HOME, page())
    }

    @Test
    fun theBackChipAndTheMusicTabReturnToNowPlaying() {
        openDriveHomeFromHome()
        compose.onNodeWithContentDescription(BACK_TO_NOW_PLAYING).performClick()
        compose.waitForIdle()
        assertTrue(!playlistOpen())
        // The From chip reopens it.
        compose.onNodeWithContentDescription("${FROM_PREFIX}Drive Home").performClick()
        compose.waitForIdle()
        assertTrue(playlistOpen())
        compose.onNodeWithContentDescription("Media").performClick()
        compose.waitForIdle()
        assertEquals(Page.MEDIA, page())
        assertTrue(!playlistOpen())
    }

    @Test
    fun nowPlayingHasNoSourceLabelAndTheFromChipOnlyForItsContext() {
        show(Page.MEDIA)
        compose.onAllNodesWithText("Spotify").assertCountEquals(0)
        compose.onNodeWithContentDescription("${FROM_PREFIX}Drive Home").assertExists()
        compose.runOnIdle { picks.playingContext.value = PlayingContext(null, "spotify:track:x", "Slow Burn") }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("${FROM_PREFIX}Drive Home").assertCountEquals(0)
    }

    @Test
    fun libraryShowsThePlaylistsAndARowOpensOne() {
        show(Page.MEDIA)
        compose.onNodeWithContentDescription(LIBRARY_LABEL).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("${OPEN_PREFIX}Sunday Slow").performClick()
        compose.waitForIdle()
        assertTrue(playlistOpen())
        assertTrue(picks.contextPlays.isEmpty())
        compose.onNodeWithText("Sunday Slow").assertExists() // the header, while its songs load
    }

    @Test
    fun signedOutTheListOffersTheExistingSignIn() {
        picks.collections[driveHome] = kotlinx.coroutines.flow.MutableStateFlow(CollectionState.NeedsSignIn)
        openDriveHomeFromHome()
        compose.onNodeWithText(SIGN_IN_TEXT).assertExists()
        compose.onNodeWithText(SIGN_IN_BUTTON).performClick()
        compose.waitForIdle()
        assertEquals(1, picks.signIns)
    }

    @Test
    fun offlineSaysSoWithoutACrash() {
        picks.collections[driveHome] = kotlinx.coroutines.flow.MutableStateFlow(CollectionState.Unavailable(CollectionState.Reason.OFFLINE))
        openDriveHomeFromHome()
        compose.onNodeWithText(unavailableText(CollectionState.Reason.OFFLINE, driveHome)).assertExists()
        knob(UiAction.Activate)
        assertTrue(picks.contextPlays.isEmpty())
    }

    @Test
    fun whileMovingSongsStillPlayByTouchAndTheAppSourcesLock() {
        fake.drivingState.value = DrivingState(speedKmh = 64, moving = true)
        openDriveHomeFromHome()
        assertTrue(playlistOpen())
        compose.onNodeWithContentDescription("Play Low Tide").performClick()
        compose.waitForIdle()
        assertEquals("spotify:track:s6", picks.contextPlays.last().second)
        compose.onNodeWithContentDescription("YT Music", substring = true).performClick()
        compose.waitForIdle()
        assertTrue("YT Music would open full screen: locked", fake.mediaCommands.none { it.startsWith("open:") })
    }
}
