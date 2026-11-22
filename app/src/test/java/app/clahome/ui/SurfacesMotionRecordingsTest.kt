package app.clahome.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import app.clahome.core.CallState
import app.clahome.core.DrivingState
import app.clahome.core.Page
import app.clahome.core.Radar
import app.clahome.core.Samples
import app.clahome.core.SpeedSource
import app.clahome.core.WazeDiagnostics
import app.clahome.core.WazeStrategy
import app.clahome.ui.motion.MotionRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The Car, Phone and Settings moments of docs/MOTION.md, recorded for the owner's sign-off, parked and, where MOTION
 * gives a different behaviour while moving, moving. Skipped unless run with `-Pmotion.record=true`:
 *     scripts/gradle-locked.sh testDebugUnitTest -Pmotion.record=true --tests '*MotionRecordings*' --console=plain
 * Output: app/build/outputs/motion/<moment>_<parked|moving>.gif and _strip.png.
 *
 * Parked only (the same behaviour moving, so a moving recording would show nothing new): the value roll (the digit
 * roll is 0.4 em in both), the attention and stale colours (time-based, 300 ms in every mode), and the call states
 * (the smooth token is critically damped in both).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class SurfacesMotionRecordingsTest(private val variant: MotionRecorder.Variant) {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val parked = DrivingState(speedKmh = 0, moving = false, night = false, speedSource = SpeedSource.CAN)
    private val moving = DrivingState(speedKmh = 48, moving = true, night = false, speedSource = SpeedSource.CAN)

    private fun parkedOnly() = assumeTrue("same behaviour moving: recorded parked only", variant == MotionRecorder.Variant.PARKED)

    private fun List<File>.written() = forEach { assertTrue("${it.path} written", it.length() > 0) }

    /** The car of the Car page golden, with a rear obstacle in amber. */
    private val car = Samples.carParked.copy(
        outsideTempC = 26f,
        radar = Radar(12, 12, 12, 12, rearLeft = 5, rearLeftMid = 4, rearRightMid = 6, rearRight = 12),
    )

    /** Slow values: the odometer ticks, the average speed rises, it cools outside, a minute of trip passes. */
    @Test
    fun carValuesRoll() {
        parkedOnly()
        val recorder = MotionRecorder(compose, variant)
        recorder.record("car_values_roll_page", Page.CAR, setup = { it.withCar(car) }) {
            at(0) { recorder.fake.car.value = car.copy(odometerKm = 48_214, avgSpeedKmh = 35, outsideTempC = 25.5f, tripTimeMin = 43) }
        }.written()
    }

    /** The seatbelt comes off and the obstacle gets close: the icons turn amber and red over 300 ms. */
    @Test
    fun carAttention() {
        parkedOnly()
        val recorder = MotionRecorder(compose, variant)
        recorder.record("car_attention", Page.CAR, setup = { it.withCar(car) }) {
            at(0) { recorder.fake.car.value = car.copy(seatbeltWarning = true, radar = car.radar!!.copy(rearLeftMid = 2)) }
        }.written()
    }

    /** The car goes quiet: the trip and status cards grey over 300 ms; then data comes back and they restore. */
    @Test
    fun carStale() {
        parkedOnly()
        val recorder = MotionRecorder(compose, variant)
        recorder.record("car_stale", Page.CAR, durationMs = 1_200, setup = { it.withCar(car) }) {
            at(0) { recorder.fake.car.value = car.copy(stale = true) }
            at(660) { recorder.fake.car.value = car }
        }.written()
    }

    /** Ringing, answered (the label and buttons crossfade in place), then the call ends (it leaves, exit token). */
    @Test
    fun phoneCallStates() {
        parkedOnly()
        val recorder = MotionRecorder(compose, variant)
        recorder.record("phone_call_states", Page.PHONE, durationMs = 1_500, setup = { it.call.value = Samples.incomingCall }) {
            at(0) { recorder.fake.call.value = CallState.Active("Alex Morgan", null, sinceMs = recorder.fake.now) }
            at(900) { recorder.fake.call.value = CallState.Idle }
        }.written()
    }

    /** The Waze strategy: the metal pill slides from Embedded to Tile (bouncy parked, smooth moving). */
    @Test
    fun settingsToggle() {
        val recorder = MotionRecorder(compose, variant)
        val diagnostics = recorder.fake.waze.diagnostics as MutableStateFlow<WazeDiagnostics>
        recorder.record("settings_toggle", Page.SETTINGS, durationMs = 900) {
            // Parked, a tap on Tile (press feedback) confirmed by the Waze host; moving, the host changes it.
            if (variant == MotionRecorder.Variant.PARKED) press({ recorder.clickables().single { node(it, "Tile") } }, downAt = 0, upAt = 0)
            at(0) { diagnostics.value = diagnostics.value.copy(preferred = WazeStrategy.TILE) }
        }.written()
    }

    /**
     * The setup code: parked, it fades and settles in from 0.96 (smooth), then hides (exit). Moving: the code was up
     * and the car moves off, so it hides on its own (exit).
     */
    @Test
    fun setupCodeReveal() {
        val recorder = MotionRecorder(compose, variant)
        if (variant == MotionRecorder.Variant.PARKED) {
            recorder.record("setup_code_reveal", Page.SETTINGS, durationMs = 1_600) {
                at(0) { click("Show setup code") }
                at(990) { click("Hide") }
            }.written()
        } else {
            recorder.record("setup_code_reveal", Page.SETTINGS, durationMs = 900, setup = { it.drivingState.value = parked }) {
                at(-1_000) { click("Show setup code") }
                at(0) { recorder.fake.drivingState.value = moving }
            }.written()
        }
    }

    /** The settings list pulled down past its top edge (the rubber band), then let go: it springs back. */
    @Test
    fun settingsOverscroll() {
        val recorder = MotionRecorder(compose, variant)
        recorder.record("settings_overscroll", Page.SETTINGS, durationMs = 1_100) {
            val start = Offset(300f, 300f)
            at(0) { compose.onRoot().performTouchInput { down(start) } }
            for (k in 1..8) at(k * 33L) { compose.onRoot().performTouchInput { moveTo(start + Offset(0f, k * 40f)) } }
            at(300) { compose.onRoot().performTouchInput { up() } }
        }.written()
    }

    private fun node(n: androidx.compose.ui.semantics.SemanticsNode, text: String): Boolean =
        n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.any { it.text == text } == true ||
            n.children.any { node(it, text) }

    private fun click(text: String) {
        val c = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput {
            down(c)
            up()
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<Array<Any>> = MotionRecorder.Variant.entries.map { arrayOf<Any>(it) }
    }
}
