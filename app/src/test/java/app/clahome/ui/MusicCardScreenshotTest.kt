package app.clahome.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.clahome.core.DrivingState
import app.clahome.core.Page
import app.clahome.core.QueueItem
import app.clahome.core.Samples
import app.clahome.media.ArtColors
import app.clahome.media.picks.PickList
import app.clahome.media.picks.PickTab
import app.clahome.ui.home.MUSIC_CARD_TAG
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * Goldens of the Home music card V1 (round 3 spec sections 5, 6 and 9): Home playing with each chip, Home with
 * nothing playing, and close-ups of the card in every list state. Fictional data only ([FakeMusicPicks]).
 * `scripts/gradle-locked.sh recordRoborazziDebug` writes src/test/screenshots/ui/<name>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MusicCardScreenshotTest {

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
        // The design doc's mock: Ocean Static / Tidewater, deep teal and blue art, 26° outside.
        fake.mediaState.value = Samples.media.copy(
            title = "Ocean Static",
            artist = "Tidewater",
            album = "Low Tide Radio",
            art = oceanArt(),
            colors = ArtColors.fromSwatches(0xFF0E7490.toInt(), 0xFF1E3A8A.toInt()),
            positionUpdatedAtMs = fake.now,
            queue = listOf(QueueItem("Night Drive", "Lumen Coast", id = 21), QueueItem("Coastline", "Harbour Kids", id = 22)),
        )
        fake.withCar(Samples.carParked.copy(outsideTempC = 26f))
    }

    private fun render() {
        fake.navigator.navigate(Page.HOME)
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { WALL_MS }) {
                UiModule.Root(fake)
            }
        }
        compose.waitForIdle()
    }

    private fun pick(label: String) {
        compose.onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performClick()
        compose.waitForIdle()
    }

    private fun home(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/ui/$name.png")
    }

    private fun card(name: String) {
        compose.waitForIdle()
        compose.onNodeWithTag(MUSIC_CARD_TAG).captureRoboImage("src/test/screenshots/ui/$name.png")
    }

    // ---- Home, playing, each chip ----

    @Test
    fun homeUpNext() {
        render()
        home("home_chip_up_next")
        card("music_card_up_next")
    }

    @Test
    fun homeRecent() {
        render()
        pick("Recent")
        home("home_chip_recent")
        card("music_card_recent")
    }

    @Test
    fun homePlaylists() {
        render()
        pick("Playlists")
        home("home_chip_playlists")
        card("music_card_playlists")
    }

    // ---- Nothing playing ----

    @Test
    fun homeNothingPlaying() {
        fake.mediaState.value = null
        render()
        home("home_nothing_playing")
        card("music_card_idle")
    }

    @Test
    fun nothingPlayingMoving() {
        // The app buttons lock (A12); the chips and covers don't (owner decision 2026-11-21).
        fake.mediaState.value = null
        fake.drivingState.value = DrivingState(speedKmh = 64, moving = true)
        render()
        card("music_card_idle_moving")
    }

    @Test
    fun nothingPlayingPlaylists() {
        fake.mediaState.value = null
        render()
        pick("Playlists")
        card("music_card_idle_playlists")
    }

    // ---- List states ----

    @Test
    fun loading() {
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Loading
        render()
        card("music_card_loading")
    }

    @Test
    fun empty() {
        picks.lists.getValue(PickTab.PLAYLISTS).value = PickList.Empty
        render()
        pick("Playlists")
        card("music_card_empty")
    }

    @Test
    fun needsSignIn() {
        picks.lists.getValue(PickTab.RECENT).value = PickList.NeedsSignIn
        render()
        pick("Recent")
        card("music_card_sign_in")
    }

    @Test
    fun needsSignInMoving() {
        picks.lists.getValue(PickTab.RECENT).value = PickList.NeedsSignIn
        fake.drivingState.value = DrivingState(speedKmh = 64, moving = true)
        render()
        pick("Recent")
        card("music_card_sign_in_moving")
    }

    @Test
    fun longTitles() {
        // Two lines at word boundaries, the rest ellipsized; a word too wide for the cover is never split.
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Ready(FakeMusicPicks.LONG_TITLES)
        render()
        card("music_card_long_titles")
    }

    @Test
    fun nothingPlayingLongTitles() {
        // Every title keeps its 2-line box, so the subtitles in a row line up when one title wraps.
        fake.mediaState.value = null
        picks.lists.getValue(PickTab.RECENT).value = PickList.Ready(FakeMusicPicks.LONG_TITLES + FakeMusicPicks.RECENT.take(2))
        render()
        card("music_card_idle_long_titles")
    }

    @Test
    fun noCoverArtYet() {
        // Covers that haven't loaded (or have no art) show their gradient placeholders.
        picks.lists.getValue(PickTab.UP_NEXT).value = PickList.Ready(FakeMusicPicks.UP_NEXT.map { it.copy(artUrl = null) })
        render()
        card("music_card_placeholders")
    }

    @Test
    fun night() {
        fake.drivingState.value = DrivingState(night = true)
        render()
        card("music_card_night")
    }

    /** A stand-in album cover: deep teal water with a pale sun (as ScreenshotTest's). */
    private fun oceanArt() = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888).also { bmp ->
        val c = Canvas(bmp)
        c.drawColor(0xFF0B3A4A.toInt())
        val sea = Paint().apply {
            shader = LinearGradient(0f, 300f, 0f, 600f, intArrayOf(0xFF0E7490.toInt(), 0xFF1E3A8A.toInt()), null, Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 330f, 600f, 600f, sea)
        val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(420f, 230f, 110f, intArrayOf(0xFFF6E7C1.toInt(), 0x00F6E7C1), null, Shader.TileMode.CLAMP)
        }
        c.drawCircle(420f, 230f, 110f, sun)
        val line = Paint().apply { color = 0x55FFFFFF }
        for (i in 0 until 6) c.drawRect(60f + i * 70f, 360f + i * 38f, 300f + i * 40f, 364f + i * 38f, line)
    }.asImageBitmap()

    private companion object {
        const val WALL_MS = 1_795_194_300_000L - 4_980_000L // Friday 20 November 2026, 15:42 London time
    }
}
