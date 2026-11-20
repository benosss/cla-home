package app.clahome.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.clahome.core.CallState
import app.clahome.core.Climate
import app.clahome.core.Doors
import app.clahome.core.DrivingState
import app.clahome.core.Gear
import app.clahome.core.Maneuver
import app.clahome.core.NextTurn
import app.clahome.core.OverlayEvent
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.SafetyIssue
import app.clahome.core.Samples
import app.clahome.core.WarningKind
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * Every screen and overlay at 1920x720 / density 240, rendered from [FakeServices].
 * `./gradlew recordRoborazziDebug` writes src/test/screenshots/ui/<name>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        fake = FakeServices(RuntimeEnvironment.getApplication())
    }

    private fun shoot(name: String, page: Page = Page.HOME) {
        fake.navigator.navigate(page)
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { WALL_MS }) {
                UiModule.Root(fake)
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/ui/$name.png")
    }

    @Test fun home() = shoot("home")

    @Test
    fun homeNightNothingPlaying() {
        fake.mediaState.value = null
        fake.drivingState.value = DrivingState(night = true)
        shoot("home_night_empty")
    }

    @Test
    fun homeDoorOpenWhileMovingShowsSafetyAlert() {
        fake.withCar(Samples.carParked.copy(doors = Doors(rearLeft = true), handbrake = false, speedKmh = 32))
        fake.drivingState.value = DrivingState(speedKmh = 32, moving = true)
        fake.overlays.post(OverlayEvent.SafetyAlert(listOf(SafetyIssue.DOOR_REAR_LEFT), 32))
        shoot("overlay_safety")
    }

    @Test
    fun incomingCall() {
        fake.overlays.post(OverlayEvent.Call(Samples.incomingCall))
        shoot("overlay_call")
    }

    @Test
    fun lowTyreWarning() {
        fake.overlays.post(OverlayEvent.Warning("tyre", WarningKind.LOW_TYRE, "Low tyre pressure", "Front right 1.8 bar"))
        shoot("overlay_warning")
    }

    @Test
    fun climateFeedback() {
        fake.overlays.post(OverlayEvent.ClimateFeedback(Climate(21.5f, 22f, fan = 4, auto = true, ac = true, recirc = false, defrost = false)))
        shoot("overlay_climate")
    }

    @Test
    fun volumeFeedback() {
        fake.overlays.post(OverlayEvent.VolumeFeedback(level = 18, max = 30, muted = false))
        shoot("overlay_volume")
    }

    @Test
    fun media() {
        fake.turn.value = NextTurn(Maneuver.RIGHT, "300 m", "Queen Victoria Street", 0)
        shoot("media", Page.MEDIA)
    }

    @Test
    fun car() {
        fake.withCar(Samples.carParked.copy(doors = Doors(frontRight = true, boot = true), gear = Gear.P, sport = false))
        shoot("car", Page.CAR)
    }

    @Test
    fun phoneDuringCall() {
        fake.call.value = CallState.Active("Alex Morgan", "+44 7700 900123", sinceMs = fake.now - 95_000)
        shoot("phone_active_call", Page.PHONE)
    }

    @Test
    fun appsWhileMoving() {
        // Pretend the unit's apps are installed (ZLink stays hidden, as on the car today).
        val pm = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        listOf(Packages.WAZE, Packages.SPOTIFY, Packages.YT_MUSIC, Packages.GOOGLE_MAPS, Packages.PLAY_STORE).forEach { pkg ->
            val info = ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = pkg; name = "$pkg.Main" } }
            pm.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg), info)
        }
        fake.drivingState.value = DrivingState(speedKmh = 48, moving = true)
        shoot("apps_moving", Page.APPS)
    }

    @Test fun settings() = shoot("settings", Page.SETTINGS)

    @Test fun spotifyAccount() = shoot("spotify_account", Page.SPOTIFY_SIGN_IN)

    private companion object {
        const val WALL_MS = 1_795_194_300_000L // Friday 20 November 2026, 17:05 UTC
    }
}
