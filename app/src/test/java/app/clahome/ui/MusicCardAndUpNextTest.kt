package app.clahome.ui

import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.clahome.core.CarAudioSource
import app.clahome.core.DrivingState
import app.clahome.core.MediaTargets
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.QueueItem
import app.clahome.core.Samples
import app.clahome.core.UiAction
import app.clahome.ui.home.ARTWORK_LOCKED_HINT
import app.clahome.ui.home.CAR_AUDIO_BUTTON
import app.clahome.ui.home.artworkLocked
import app.clahome.ui.home.artworkTarget
import app.clahome.ui.home.carAudioHint
import app.clahome.ui.pages.upNextEmptyText
import app.clahome.ui.pages.upNextRows
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
 * The music card's artwork tap and car-audio hint, and the Media page's Up next taps, wired to [FakeServices].
 * Screenshots: `home_car_on_radio`, `home_moving_art_locked`, `media_queue_end`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MusicCardAndUpNextTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices

    private val queue = listOf(
        QueueItem("Harbour Lights", "Tidewater", id = 11),
        QueueItem("Northbound", "Tidewater", id = 12),
        QueueItem("Salt Air", "Coastline", id = 13),
    )

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        val app = RuntimeEnvironment.getApplication()
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        fake = FakeServices(app)
        fake.mediaState.value = fake.mediaState.value!!.copy(queue = queue)
    }

    private fun show(page: Page = Page.HOME) {
        fake.navigator.navigate(page)
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { WALL_MS }) {
                UiModule.Root(fake)
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/ui/$name.png")
    }

    private fun moving() {
        fake.drivingState.value = DrivingState(speedKmh = 64, moving = true)
    }

    // ---- Pure rules ----

    @Test
    fun theHintNamesTheCarsSourceOnlyWhileTheUnitPlaysAndTheCarIsNotOnAux() {
        val playing = Samples.media
        val car = Samples.carParked
        assertEquals(
            "The car is on Radio. Switch it to AUX to hear this.",
            carAudioHint(car.copy(audioSource = CarAudioSource.RADIO), playing),
        )
        assertEquals("The car is on CD. Switch it to AUX to hear this.", carAudioHint(car.copy(audioSource = CarAudioSource.DISC), playing))
        assertEquals("The car is on FM radio. Switch it to AUX to hear this.", carAudioHint(car.copy(audioSource = CarAudioSource.FM), playing))
        assertEquals("The car's audio is off. Switch it to AUX to hear this.", carAudioHint(car.copy(audioSource = CarAudioSource.POWER_OFF), playing))

        assertNull("on AUX", carAudioHint(car.copy(audioSource = CarAudioSource.AUX), playing))
        assertNull("unknown source", carAudioHint(car.copy(audioSource = null), playing))
        assertNull("a code that names a screen", carAudioHint(car.copy(audioSource = CarAudioSource.GPS), playing))
        assertNull("paused", carAudioHint(car.copy(audioSource = CarAudioSource.RADIO), playing.copy(isPlaying = false)))
        assertNull("nothing playing", carAudioHint(car.copy(audioSource = CarAudioSource.RADIO), null))
        assertNull("stale car data", carAudioHint(car.copy(audioSource = CarAudioSource.RADIO, stale = true), playing))
        // The phone's Bluetooth audio plays through the unit too.
        assertTrue(carAudioHint(car.copy(audioSource = CarAudioSource.RADIO), playing.copy(appPackage = Packages.BT_AUDIO)) != null)
    }

    @Test
    fun theArtworkOpensTheAppAndLocksWhileMovingExceptCarUis() {
        assertEquals(Packages.SPOTIFY, artworkTarget(Packages.SPOTIFY))
        assertEquals(Packages.BT_AUDIO, artworkTarget(Packages.BT_AUDIO))
        assertEquals("a stock BT session opens the stock BT screen, not the stock launcher", Packages.BT_AUDIO, artworkTarget(Packages.STOCK_LAUNCHER))

        assertFalse(artworkLocked(Packages.SPOTIFY, moving = false))
        assertTrue(artworkLocked(Packages.SPOTIFY, moving = true))
        assertTrue(artworkLocked(Packages.YT_MUSIC, moving = true))
        assertFalse(artworkLocked(Packages.BT_AUDIO, moving = true))
        assertFalse(artworkLocked(Packages.ZLINK, moving = true))
    }

    @Test
    fun upNextShowsAtMostFourRowsAndSaysWhyItIsEmpty() {
        val many = (1L..10L).map { QueueItem("Song $it", "Artist", id = it) }
        assertEquals(4, upNextRows(Samples.media.copy(queue = many)).size)
        assertEquals("Nothing queued", upNextEmptyText(null))
        assertEquals("The app doesn't share its queue", upNextEmptyText(Samples.media))
        assertEquals("Nothing after this song", upNextEmptyText(Samples.media.copy(queue = emptyList(), queueShared = true)))
        assertEquals("The phone doesn't share its queue", upNextEmptyText(Samples.media.copy(appPackage = Packages.BT_AUDIO)))
    }

    // ---- Home: artwork ----

    @Test
    fun tappingTheArtworkWhenParkedOpensTheSongInItsApp() {
        show()
        compose.onNodeWithContentDescription("Open Spotify").performClick()
        compose.waitForIdle()
        assertEquals(listOf("open:${Packages.SPOTIFY}"), fake.mediaCommands)
    }

    @Test
    fun tappingTheArtworkWhileMovingShowsTheLockHintInstead() {
        moving()
        show()
        compose.onAllNodesWithText(ARTWORK_LOCKED_HINT).assertCountEquals(0)
        compose.onNodeWithContentDescription("Open Spotify").performClick()
        compose.waitForIdle()
        assertTrue(fake.mediaCommands.isEmpty())
        compose.onNodeWithText(ARTWORK_LOCKED_HINT).assertExists()
        capture("home_moving_art_locked")
    }

    @Test
    fun theBluetoothArtworkOpensTheStockScreenEvenWhileMoving() {
        moving()
        fake.mediaState.value = fake.mediaState.value!!.copy(appPackage = Packages.BT_AUDIO, appLabel = "Bluetooth")
        show()
        compose.onNodeWithContentDescription("Open Bluetooth").performClick()
        compose.waitForIdle()
        assertEquals(listOf("open:${Packages.BT_AUDIO}"), fake.mediaCommands)
    }

    // ---- Home: car audio source ----

    @Test
    fun theCardAsksForAuxWhileTheCarIsOnTheRadioAndHidesOnAux() {
        fake.withCar(Samples.carParked.copy(outsideTempC = 26f, audioSource = CarAudioSource.RADIO))
        show()
        compose.onNodeWithText("The car is on Radio. Switch it to AUX to hear this.").assertExists()
        capture("home_car_on_radio")

        compose.onNodeWithText(CAR_AUDIO_BUTTON).performClick()
        compose.waitForIdle()
        assertEquals(listOf("open:${MediaTargets.CAR_AUDIO}"), fake.mediaCommands)

        fake.withCar(fake.car.value.copy(audioSource = CarAudioSource.AUX))
        compose.waitForIdle()
        compose.onAllNodesWithText(CAR_AUDIO_BUTTON).assertCountEquals(0)
    }

    @Test
    fun noHintForAnUnknownSourceOrWhilePaused() {
        show()
        compose.onAllNodesWithText(CAR_AUDIO_BUTTON).assertCountEquals(0)
        fake.mediaState.value = fake.mediaState.value!!.copy(isPlaying = false)
        fake.withCar(Samples.carParked.copy(audioSource = CarAudioSource.RADIO))
        compose.waitForIdle()
        compose.onAllNodesWithText(CAR_AUDIO_BUTTON).assertCountEquals(0)
    }

    // ---- Media: Up next ----

    @Test
    fun tappingAnUpNextRowPlaysIt() {
        show(Page.MEDIA)
        compose.onNodeWithText("Northbound").performClick()
        compose.waitForIdle()
        assertEquals(listOf("skipTo:12"), fake.mediaCommands)
    }

    @Test
    fun onMediaTheKnobSwitchesTabsAndUpNextIsTouchOnly() {
        // Owner decision 2026-11-21 (F4): Media has no page level (push = play/pause, AppGraph's), so a turn is a tab
        // step and never reaches the queue.
        show(Page.MEDIA)
        fake.uiActions.tryEmit(UiAction.FocusNext)
        compose.waitForIdle()
        assertEquals(Page.PHONE, fake.navigator.page.value)
        assertTrue(fake.mediaCommands.isEmpty())
    }

    @Test
    fun entriesWithoutAQueueIdCannotBeTapped() {
        fake.mediaState.value = fake.mediaState.value!!.copy(queue = listOf(QueueItem("No id", "Artist")))
        show(Page.MEDIA)
        compose.onNodeWithText("No id").performClick()
        compose.waitForIdle()
        assertTrue(fake.mediaCommands.isEmpty())
    }

    @Test
    fun theEndOfTheQueueSaysSo() {
        fake.mediaState.value = fake.mediaState.value!!.copy(queue = emptyList(), queueShared = true)
        show(Page.MEDIA)
        compose.onNodeWithText("Nothing after this song").assertExists()
        capture("media_queue_end")
    }

    private companion object {
        const val WALL_MS = 1_795_194_300_000L - 4_980_000L // Friday 20 November 2026, 15:42 London time
    }
}
