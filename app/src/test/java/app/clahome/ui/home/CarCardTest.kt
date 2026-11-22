package app.clahome.ui.home

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.provider.Settings
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.clahome.ui.motion.SoftwareLayers
import app.clahome.core.CarState
import app.clahome.core.Climate
import app.clahome.core.Doors
import app.clahome.core.Page
import app.clahome.core.QuickToggleAction
import app.clahome.core.QuickToggleKind
import app.clahome.core.QuickToggleState
import app.clahome.core.Samples
import app.clahome.ui.Attention
import app.clahome.ui.CarStatus
import app.clahome.ui.FakeServices
import app.clahome.ui.UiModule
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import app.clahome.ui.theme.Icons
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
 * The Home car card, option C (round 3, owner decision 2026-11-22): its two faces and the text rules, the climate
 * corner, and the three round toggles, as pure rules and on the real Home from [FakeServices].
 * Goldens: `home` (normal), `home_door_open` (the driver's door open).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CarCardTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices

    private val parked = Samples.carParked

    private var rootView: View? = null

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        val app = RuntimeEnvironment.getApplication()
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        fake = FakeServices(app)
        fake.withCar(parked)
    }

    private fun showHome() {
        fake.navigator.navigate(Page.HOME)
        compose.setContent {
            rootView = LocalView.current
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { WALL_MS }) { UiModule.Root(fake) }
        }
        compose.waitForIdle()
    }

    private fun open(vararg parts: CarPart) = carCardView(parked.copy(doors = doorsOf(*parts))) as CarCardView.Open

    private fun doorsOf(vararg parts: CarPart) = Doors(
        frontRight = CarPart.DRIVER_DOOR in parts,
        frontLeft = CarPart.PASSENGER_DOOR in parts,
        rearLeft = CarPart.REAR_LEFT_DOOR in parts,
        rearRight = CarPart.REAR_RIGHT_DOOR in parts,
        boot = CarPart.BOOT in parts,
        bonnet = CarPart.BONNET in parts,
    )

    // ---- The two faces ----

    @Test
    fun everythingClosedIsTheNormalFace() {
        assertEquals(CarCardView.Normal(CarStatus("All closed", Attention.OK)), carCardView(parked))
    }

    @Test
    fun eachPartOnItsOwnOpensTheCardWithItsNameAndPlace() {
        // Right-hand drive: the driver's door is FRONT RIGHT, the passenger's front left.
        val expected = mapOf(
            CarPart.DRIVER_DOOR to ("Driver door" to "Front right"),
            CarPart.PASSENGER_DOOR to ("Passenger door" to "Front left"),
            CarPart.REAR_LEFT_DOOR to ("Rear door" to "Rear left"),
            CarPart.REAR_RIGHT_DOOR to ("Rear door" to "Rear right"),
            CarPart.BOOT to ("Boot" to "Rear"),
            CarPart.BONNET to ("Bonnet" to "Front"),
        )
        assertEquals(CarPart.entries.toSet(), expected.keys)
        expected.forEach { (part, words) ->
            val face = open(part)
            assertEquals(part.name, listOf(part), face.parts)
            assertEquals(part.name, words.first, face.title)
            assertEquals(part.name, words.second, face.location)
            assertEquals(part.name, "${words.first} open", face.text)
        }
        assertEquals("Driver door open", open(CarPart.DRIVER_DOOR).text)
    }

    @Test
    fun theCarLayerSidesMapToTheRightParts() {
        assertEquals(listOf(CarPart.DRIVER_DOOR), openParts(Doors(frontRight = true)))
        assertEquals(listOf(CarPart.PASSENGER_DOOR), openParts(Doors(frontLeft = true)))
        assertEquals(CarPart.entries.toList(), openParts(Doors(true, true, true, true, true, true)))
        assertTrue(openParts(Doors()).isEmpty())
    }

    @Test
    fun severalPartsAreCountedWithTheLidsByName() {
        assertEquals("2 doors", open(CarPart.DRIVER_DOOR, CarPart.REAR_LEFT_DOOR).title)
        assertEquals("2 doors open", open(CarPart.DRIVER_DOOR, CarPart.REAR_LEFT_DOOR).text)
        assertEquals("Boot and 1 door", open(CarPart.BOOT, CarPart.PASSENGER_DOOR).title)
        assertEquals("Boot and bonnet", open(CarPart.BOOT, CarPart.BONNET).title)
        assertEquals("Boot, bonnet and 2 doors", open(CarPart.BOOT, CarPart.BONNET, CarPart.DRIVER_DOOR, CarPart.REAR_RIGHT_DOOR).title)
        assertEquals("4 doors", open(CarPart.DRIVER_DOOR, CarPart.PASSENGER_DOOR, CarPart.REAR_LEFT_DOOR, CarPart.REAR_RIGHT_DOOR).title)
        assertEquals("Bonnet and 3 doors", open(CarPart.BONNET, CarPart.DRIVER_DOOR, CarPart.PASSENGER_DOOR, CarPart.REAR_LEFT_DOOR).title)
        // Every open part is in the drawing.
        assertEquals(listOf(CarPart.PASSENGER_DOOR, CarPart.BOOT), open(CarPart.BOOT, CarPart.PASSENGER_DOOR).parts)
    }

    @Test
    fun severalPartsListUpToTwoDoorPlaces() {
        assertEquals("Front right\nRear left", open(CarPart.DRIVER_DOOR, CarPart.REAR_LEFT_DOOR).location)
        assertEquals("Front left", open(CarPart.BOOT, CarPart.PASSENGER_DOOR).location)
        assertNull(open(CarPart.BOOT, CarPart.BONNET).location)
        assertNull(open(CarPart.DRIVER_DOOR, CarPart.PASSENGER_DOOR, CarPart.REAR_LEFT_DOOR).location)
        // "Boot and 2 doors" takes two lines: no places under it, so the column fits the card.
        assertNull(open(CarPart.BOOT, CarPart.DRIVER_DOOR, CarPart.REAR_LEFT_DOOR).location)
        assertEquals("Front right", open(CarPart.BONNET, CarPart.DRIVER_DOOR).location)
    }

    @Test
    fun eachFaceCarriesWhatItDraws() {
        // The swap's outgoing face keeps drawing its own state, never the incoming one's.
        val face = open(CarPart.DRIVER_DOOR)
        assertEquals(Doors(frontRight = true), face.doors)
        val status = CarStatus("Low tyre", Attention.WARNING)
        assertEquals(CarCardView.Normal(status), carCardView(parked, status))
    }

    @Test
    fun midSwapNeitherFaceDrawsTheOtherOnesState(): Unit = SoftwareLayers.during {
        // Animations on, the clock frozen part-way through the swap (docs/MOTION.md: never a blink, never a flash).
        fake.navigator.navigate(Page.HOME)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            rootView = LocalView.current
            CompositionLocalProvider(LocalAnimate provides true, LocalWallClock provides { WALL_MS }) { UiModule.Root(fake) }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithText("All closed").assertExists()

        // Opening: the fading normal face still says "All closed" (green), never carStatus's red "Driver door open".
        compose.runOnIdle { fake.withCar(parked.copy(doors = Doors(frontRight = true))) }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(48)
        compose.onAllNodesWithText("Driver door open").assertCountEquals(0)
        assertFalse("no red on the car card mid-swap", carCardHasRed())

        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithText("Driver door").assertExists()

        // Closing: the fading open face keeps its amber door while it still says "Driver door".
        compose.runOnIdle { fake.withCar(parked) }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(48)
        if (compose.onAllNodesWithText("Driver door").fetchSemanticsNodes().isNotEmpty()) {
            assertTrue("the outgoing open face still draws its open door in amber", carCardHasAmber())
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithText("All closed").assertExists()
    }

    /** The car card's area (left column, under the clock card). */
    private fun carCardPixels(): IntArray {
        // Drawn in software from the window (the paused clock never gives captureToImage a real frame); the test runs
        // inside SoftwareLayers.during so the animated layers can be drawn that way.
        val v = rootView!!.rootView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { v.draw(Canvas(bmp)) }
        // Inset past the rounded corners, where the room's glow shows through.
        val x0 = 24 + 30
        val y0 = 24 + 288 + 24 + 30
        val w = 400 - 60
        val h = 360 - 60
        return IntArray(w * h).also { bmp.getPixels(it, 0, w, x0, y0, w, h) }
    }

    private fun carCardHasRed(): Boolean = carCardPixels().any { c ->
        AndroidColor.red(c) > 170 && AndroidColor.green(c) < 110 && AndroidColor.blue(c) < 110
    }

    private fun carCardHasAmber(): Boolean = carCardPixels().any { c ->
        val r = AndroidColor.red(c)
        val g = AndroidColor.green(c)
        val b = AndroidColor.blue(c)
        r > 90 && r - b > 70 && g - b > 30 && r > g
    }

    @Test
    fun theOpenFaceNeedsLiveData() {
        // Before the first frame, or once stale (E6), the doors may have changed: the normal face says why.
        assertTrue(carCardView(CarState(doors = Doors(frontRight = true))) is CarCardView.Normal)
        assertTrue(carCardView(parked.copy(doors = Doors(frontRight = true), stale = true)) is CarCardView.Normal)
    }

    @Test
    fun theClimateCornerShowsTheModeOverTheDriversSetPoint() {
        assertEquals(ClimateReadout("Auto", "21.5°"), climateReadout(parked.climate))
        val manual = Climate(leftC = 20f, rightC = 22f, fan = 2, auto = false, ac = true, recirc = false, defrost = false)
        // The driver's side is the right (RHD).
        assertEquals(ClimateReadout("Manual", "22°"), climateReadout(manual))
        assertEquals(ClimateReadout("Climate", "Off"), climateReadout(manual.copy(on = false)))
        assertEquals(ClimateReadout("Climate", "—"), climateReadout(null))
    }

    @Test
    fun theBadgeFollowsTheStatus() {
        assertEquals(Icons.Check, badgeIcon(Attention.OK))
        assertEquals(Icons.Alert, badgeIcon(Attention.WARNING))
        assertEquals(Icons.Info, badgeIcon(Attention.NONE))
    }

    @Test
    fun toggleLooks() {
        val on = QuickToggleState(QuickToggleKind.WIFI, on = true, detail = "On")
        assertEquals(ToggleLook(lit = true, alpha = 1f, tappable = true), toggleLook(on))
        assertEquals(ToggleLook(lit = false, alpha = 1f, tappable = true), toggleLook(on.copy(on = false, detail = "Off")))
        // Unknown counts as off.
        assertFalse(toggleLook(on.copy(on = null)).lit)
        // Switching: dimmed a little, no second tap.
        assertEquals(ToggleLook(lit = true, alpha = 0.7f, tappable = false), toggleLook(on.copy(busy = true)))
        // Unavailable (no SIM, or the phone screen while moving): dimmed, never lit, no tap.
        val bt = QuickToggleState(
            QuickToggleKind.PHONE_BLUETOOTH,
            on = true,
            enabled = false,
            detail = "When parked",
            action = QuickToggleAction.OPEN_STOCK_SCREEN,
            lockedWhileMoving = true,
        )
        assertEquals(ToggleLook(lit = false, alpha = 0.4f, tappable = false), toggleLook(bt))
        assertEquals(listOf("Wi-Fi", "Data", "Bluetooth"), QuickToggleKind.entries.map(::toggleLabel))
    }

    // ---- On the real Home ----

    @Test
    fun theNormalCardShowsTheBadgeTheClimateAndTheToggles() {
        showHome()
        compose.onNodeWithText("All closed").assertExists()
        compose.onNodeWithText("Auto").assertExists()
        compose.onNodeWithText("21.5°").assertExists()
        // No odometer, trip or average speed on Home any more: they are on the Car page.
        compose.onAllNodesWithText("Odometer").assertCountEquals(0)
        compose.onAllNodesWithText("Avg speed").assertCountEquals(0)
        compose.onAllNodesWithText("Trip time").assertCountEquals(0)
        assertEquals("Off", stateOf("Wi-Fi"))
        assertEquals("On", stateOf("Data"))
        assertEquals("iPhone connected", stateOf("Bluetooth"))
    }

    @Test
    fun theTogglesDrawOnAndOffAndFollowTheSystem() {
        showHome()
        assertTrue("Wi-Fi off: a dark disc", discBrightness("Wi-Fi") < 0.25f)
        assertTrue("Data on: a white disc", discBrightness("Data") > 0.8f)
        assertTrue("Bluetooth on: a white disc", discBrightness("Bluetooth") > 0.8f)
        compose.runOnIdle {
            fake.quickControls.value = fake.quickControls.value.let {
                it.copy(wifi = it.wifi.copy(on = true, detail = "On"), mobileData = it.mobileData.copy(on = false, detail = "Off"))
            }
        }
        compose.waitForIdle()
        assertTrue("Wi-Fi on", discBrightness("Wi-Fi") > 0.8f)
        assertTrue("Data off", discBrightness("Data") < 0.25f)
        assertEquals("On", stateOf("Wi-Fi"))
    }

    @Test
    fun eachToggleIsOneTap() {
        showHome()
        compose.onNodeWithContentDescription("Wi-Fi").performClick()
        compose.onNodeWithContentDescription("Data").performClick()
        compose.onNodeWithContentDescription("Bluetooth").performClick()
        compose.waitForIdle()
        assertEquals(listOf(QuickToggleKind.WIFI, QuickToggleKind.MOBILE_DATA, QuickToggleKind.PHONE_BLUETOOTH), fake.toggled)
        // An unavailable one ignores the tap.
        compose.runOnIdle { fake.quickControls.value = fake.quickControls.value.let { it.copy(mobileData = it.mobileData.copy(enabled = false, detail = "No SIM")) } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Data").performClick()
        compose.waitForIdle()
        assertEquals(3, fake.toggled.size)
    }

    @Test
    fun aDoorOpeningSwitchesTheCardAndClosingItComesBack() {
        showHome()
        compose.runOnIdle { fake.withCar(parked.copy(doors = Doors(frontRight = true))) }
        compose.waitForIdle()
        compose.onNodeWithText("Driver door").assertExists()
        compose.onNodeWithText("open").assertExists()
        compose.onNodeWithText("Front right").assertExists()
        compose.onAllNodesWithText("All closed").assertCountEquals(0)
        // The climate stays in its corner; the toggles give way to the drawing.
        compose.onNodeWithText("21.5°").assertExists()
        compose.onAllNodesWithText("Wi-Fi").assertCountEquals(0)

        compose.runOnIdle { fake.withCar(parked.copy(doors = Doors(frontRight = true, rearLeft = true, boot = true))) }
        compose.waitForIdle()
        compose.onNodeWithText("Boot and 2 doors").assertExists()

        compose.runOnIdle { fake.withCar(parked) }
        compose.waitForIdle()
        compose.onNodeWithText("All closed").assertExists()
        compose.onAllNodesWithText("open").assertCountEquals(0)
        compose.onNodeWithText("Wi-Fi").assertExists()
    }

    private fun stateOf(label: String): String =
        compose.onNodeWithContentDescription(label).fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    /**
     * The disc's brightness (0..1) 30 px left of its centre, clear of the icon and the ring, from the window drawn in
     * software (Robolectric has no window capture).
     */
    private fun discBrightness(label: String): Float {
        compose.waitForIdle()
        val bounds = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
        val v = rootView!!.rootView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { v.draw(Canvas(bmp)) }
        // The disc is 88 px, centred over its label at the top of the toggle.
        val c = bmp.getPixel(((bounds.left + bounds.right) / 2 - 30).toInt(), (bounds.top + 44).toInt())
        return (AndroidColor.red(c) + AndroidColor.green(c) + AndroidColor.blue(c)) / (3f * 255f)
    }

    private companion object {
        const val WALL_MS = 1_795_194_300_000L - 4_980_000L
    }
}
