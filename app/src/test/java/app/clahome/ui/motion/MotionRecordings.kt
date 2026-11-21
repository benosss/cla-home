package app.clahome.ui.motion

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.clahome.core.Samples
import app.clahome.media.ArtColors
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The catalogue moments recorded for the owner's sign-off (docs/MOTION.md "Verification"), each parked and moving.
 * Skipped unless run with `-Pmotion.record=true`:
 *     scripts/gradle-locked.sh testDebugUnitTest -Pmotion.record=true --tests '*MotionRecordings*' --console=plain
 * Output: app/build/outputs/motion/<moment>_<parked|moving>.gif and <moment>_<parked|moving>_strip.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class MotionRecordings(private val variant: MotionRecorder.Variant) {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** Any press: the play button scales down on finger-down and springs back on release (press / release). */
    @Test
    fun pressPlay() {
        val recorder = MotionRecorder(compose, variant)
        val files = recorder.record("press_play", setup = { it.mediaState.value = oceanStatic(it) }) {
            press({ recorder.playButton() }, downAt = 0, upAt = 200)
        }
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** The sample song of the screenshot tests: Ocean Static by Tidewater, teal and blue art. */
    private fun oceanStatic(fake: app.clahome.ui.FakeServices) = Samples.media.copy(
        title = "Ocean Static",
        artist = "Tidewater",
        album = "Low Tide Radio",
        art = fake.mediaState.value?.art,
        colors = ArtColors.fromSwatches(0xFF0E7490.toInt(), 0xFF1E3A8A.toInt()),
        positionUpdatedAtMs = fake.now,
    )

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<Array<Any>> = MotionRecorder.Variant.entries.map { arrayOf<Any>(it) }
    }
}
