package app.clahome.ui

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import app.clahome.core.CallState
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.Samples
import app.clahome.ui.overlay.CallBarBody
import app.clahome.ui.overlay.CallBarState
import app.clahome.ui.theme.Ink
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.LocalWallClock
import app.clahome.ui.theme.px
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * Our call bar, which covers the stock call window (owner request 2026-11-24), in each call state, and Home while it
 * is up (no call card of its own then). `scripts/gradle-locked.sh recordRoborazziDebug` writes the goldens.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CallBarScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private val now = 1_000_000L

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        CallBarState.shown.value = false
        CallBarState.focus.value = -1
    }

    @After
    fun tearDown() {
        CallBarState.shown.value = false
        CallBarState.focus.value = -1
    }

    private fun bar(name: String, call: CallState, focused: Int = -1, night: Boolean = false) {
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalInk provides if (night) Ink.Night else Ink.Day) {
                // Over a mid-grey, like the map it sits on, so the edge and the corners show.
                Box(Modifier.testTag(TAG).background(Color(0xFF3A3F47)).padding(24.px)) {
                    CallBarBody(call, remember { mutableLongStateOf(now) }, focused, onAnswer = {}, onHangUp = {})
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(TAG).captureRoboImage("src/test/screenshots/ui/$name.png")
    }

    @Test
    fun ringingWithTheKnobOnAnswer() = bar("call_bar_ringing", Samples.incomingCall, focused = 1)

    @Test
    fun dialing() = bar("call_bar_dialing", CallState.Dialing("Mum", "+44 7700 900456"))

    @Test
    fun activeWithANumberOnly() = bar("call_bar_active", CallState.Active(null, "+44 20 7946 0958", sinceMs = now - 95_000))

    @Test
    fun activeAtNight() = bar("call_bar_active_night", CallState.Active("Alex Morgan", "+44 7700 900123", sinceMs = now - 95_000), night = true)

    @Test
    fun homeDrawsNoCallCardWhileTheBarIsUp() {
        val app = RuntimeEnvironment.getApplication()
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        val fake = FakeServices(app)
        fake.withCar(Samples.carParked.copy(outsideTempC = 26f))
        CallBarState.shown.value = true
        fake.overlays.post(OverlayEvent.Call(Samples.incomingCall))
        fake.navigator.navigate(Page.HOME)
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { 1_795_194_300_000L - 4_980_000L }) {
                UiModule.Root(fake)
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/ui/home_call_bar_up.png")
    }

    private companion object {
        const val TAG = "call-bar"
    }
}
