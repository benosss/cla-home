package app.clahome.system.waze

import app.clahome.core.Packages
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Waze's keyboard in our panel sends Waze full screen; nothing else does. */
class WazeKeyboardRulesTest {
    private val panel = setOf(3)

    @Test
    fun keyboardForWazeInThePanelGoesFullScreen() {
        assertTrue(WazeKeyboardRules.goFullScreen(true, Packages.WAZE, panel, 320))
    }

    @Test
    fun anythingElseStays() {
        assertFalse("no keyboard", WazeKeyboardRules.goFullScreen(true, Packages.WAZE, panel, 0))
        assertFalse("unreadable", WazeKeyboardRules.goFullScreen(true, Packages.WAZE, panel, null))
        assertFalse("our own keyboard (sign-in)", WazeKeyboardRules.goFullScreen(true, Packages.SELF, panel, 320))
        assertFalse("Waze already full screen", WazeKeyboardRules.goFullScreen(true, Packages.WAZE, setOf(0), 320))
        assertFalse("stacks unreadable", WazeKeyboardRules.goFullScreen(true, Packages.WAZE, null, 320))
        assertFalse("Home not in front", WazeKeyboardRules.goFullScreen(false, Packages.WAZE, panel, 320))
    }
}
