package app.clahome.core

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntSize
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/**
 * Proves the JVM screenshot setup matches the head unit: 1920x720 px at density 240 on SDK 28.
 * `./gradlew recordRoborazziDebug` writes the image; `verifyRoborazziDebug` compares against it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotHarnessTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun defaultDeviceIsTheHeadUnit() {
        val metrics = RuntimeEnvironment.getApplication().resources.displayMetrics
        assertEquals(1920, metrics.widthPixels)
        assertEquals(720, metrics.heightPixels)
        assertEquals(240, metrics.densityDpi)
        assertEquals(1.5f, metrics.density)
        assertEquals(Build.VERSION_CODES.P, Build.VERSION.SDK_INT)
    }

    @Test
    fun rendersFullScreenAt1920x720() {
        compose.setContent {
            // Physical-pixel layout as in docs/DESIGN.md: 24 px padding, 112 px rail card, radius 28.
            val px = LocalDensity.current
            Box(Modifier.fillMaxSize().background(Color(0xFF060608))) {
                with(px) {
                    Box(
                        Modifier
                            .offset(24.toDp(), 24.toDp())
                            .size(112.toDp(), 672.toDp())
                            .background(Color(0xDB111115), RoundedCornerShape(28.toDp()))
                            .border(1.toDp(), Color(0x14FFFFFF), RoundedCornerShape(28.toDp())),
                    )
                    BasicText(
                        text = "1920 × 720 · density 240",
                        style = TextStyle(color = Color.White, fontSize = 40.toSp()),
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }
        val root = compose.onRoot()
        assertEquals(IntSize(1920, 720), root.fetchSemanticsNode().size)
        root.captureRoboImage("src/test/screenshots/core/harness_1920x720.png")
    }
}
