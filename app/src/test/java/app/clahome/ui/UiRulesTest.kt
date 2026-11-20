package app.clahome.ui

import app.clahome.core.CarState
import app.clahome.core.Climate
import app.clahome.core.ConnectionKind
import app.clahome.core.ConnectivityState
import app.clahome.core.Doors
import app.clahome.core.Page
import app.clahome.core.SafetyIssue
import app.clahome.core.Samples
import app.clahome.core.Tpms
import app.clahome.ui.components.BlobMotion
import app.clahome.ui.home.carStatus
import app.clahome.ui.home.connectionLabel
import app.clahome.ui.overlay.climateLine
import app.clahome.ui.overlay.issueText
import app.clahome.ui.pages.statusLines
import app.clahome.ui.theme.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiRulesTest {

    @Test
    fun layoutAddsUpTo1920() {
        assertEquals(160, Tokens.CONTENT_X)
        assertEquals(584, Tokens.MUSIC_X)
        assertEquals(1168, Tokens.WAZE_X) // the call overlay dims only x < 1168
        assertEquals(728, Tokens.WAZE_W)
        assertEquals(672, Tokens.USABLE_H)
    }

    @Test
    fun blobMotionFollowsTheDesignFormulas() {
        assertEquals(0.375f, BlobMotion.phaseRate(0), 1e-6f)
        assertEquals(0.75f, BlobMotion.phaseRate(30), 1e-6f)
        assertEquals(1f, BlobMotion.amplitude(0), 1e-6f)
        assertEquals(1.5f, BlobMotion.amplitude(80), 1e-6f)
        assertEquals(0.42f, BlobMotion.glow(0, night = false), 1e-6f)
        assertEquals(0.6f, BlobMotion.glow(200, night = false), 1e-6f)
        assertEquals(0.15f, BlobMotion.glow(50, night = true), 1e-6f)
        val o = FloatArray(6)
        BlobMotion.offsets(0f, 1f, o)
        assertEquals(0f, o[0], 1e-6f)
        assertEquals(130f, o[1], 1e-6f)
        assertEquals(280f, o[2], 1e-6f)
        BlobMotion.offsets(0f, 2f, o)
        assertEquals(260f, o[1], 1e-6f)
    }

    @Test
    fun carStatusPill() {
        assertEquals("No data", carStatus(CarState()).text)
        assertEquals("All closed", carStatus(Samples.carParked).text)
        assertEquals("Driver's door open", carStatus(Samples.carParked.copy(doors = Doors(frontRight = true))).text)
        assertEquals("2 open", carStatus(Samples.carParked.copy(doors = Doors(boot = true, rearLeft = true))).text)
        assertEquals("Low tyre", carStatus(Samples.carParked.copy(tpmsSupported = true, tpms = Tpms(250, 250, 180, 250))).text)
        // The fixed 260 placeholder never reads as low.
        assertEquals("All closed", carStatus(Samples.carParked.copy(tpmsSupported = false, tpms = Tpms(100, 100, 100, 100))).text)
    }

    @Test
    fun carPageStatusLines() {
        assertEquals("Doors, boot and bonnet closed", statusLines(Samples.carParked).single().text)
        val open = statusLines(Samples.carParked.copy(doors = Doors(bonnet = true), seatbeltWarning = true))
        assertEquals(listOf("Bonnet open", "Seatbelt not fastened"), open.map { it.text })
    }

    @Test
    fun overlayTexts() {
        assertEquals("Rear left door open", issueText(listOf(SafetyIssue.DOOR_REAR_LEFT)))
        assertEquals("Boot open + 1 more", issueText(listOf(SafetyIssue.BOOT, SafetyIssue.SEATBELT)))
        assertEquals("AUTO · A/C on · Recirc off", climateLine(Climate(21f, 21f, 3, auto = true, ac = true, recirc = false, defrost = false)))
        assertEquals("SIM 4G", connectionLabel(Samples.connectivity))
        assertEquals("Hotspot", connectionLabel(ConnectivityState(kind = ConnectionKind.HOTSPOT)))
        assertEquals("Offline", connectionLabel(ConnectivityState()))
    }

    @Test
    fun navigatorBackAndRail() {
        val nav = NavigatorImpl()
        assertFalse(nav.back())
        nav.navigate(Page.SPOTIFY_SIGN_IN)
        assertEquals(Page.APPS, NavigatorImpl.railPageOf(Page.SPOTIFY_SIGN_IN))
        assertEquals(Page.APPS, nav.railNeighbour(+1)) // clamps at the end of the rail
        assertTrue(nav.back())
        assertEquals(Page.SETTINGS, nav.page.value)
        nav.back()
        assertEquals(Page.APPS, nav.page.value)
        assertEquals(Page.CAR, nav.railNeighbour(-1))
        nav.back()
        assertEquals(Page.HOME, nav.page.value)
        assertEquals(Page.HOME, nav.railNeighbour(-1))
    }

    @Test
    fun knobFocusMovesWithinBoundsAndActivates() {
        val f = KnobFocus()
        var activated = -1
        f.bind(3) { activated = it }
        f.activate()
        assertEquals(-1, activated) // nothing focused until the knob is used
        f.move(1)
        assertEquals(0, f.index)
        f.move(5)
        assertEquals(2, f.index)
        f.activate()
        assertEquals(2, activated)
        f.bind(2) { activated = it }
        assertEquals(1, f.index)
    }

    @Test
    fun formatting() {
        assertEquals("1:35", Format.duration(95_000))
        assertEquals("1:01:05", Format.duration(3_665_000))
        assertEquals("0:42", Format.hoursMinutes(42))
        assertEquals("21.5°", Format.temp(21.5f))
        assertEquals("29°", Format.temp(29f))
        assertEquals("AM", Format.initials("Alex Morgan"))
        assertEquals("?", Format.initials(null))
        assertEquals("48,213", Format.number(48_213))
    }
}
