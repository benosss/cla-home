package app.clahome.system

import app.clahome.CrashGuard
import app.clahome.core.Packages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parked-only enforcement (A12), ZLink rate limit (I2/B12) and the crash-loop guard (H1/H6). */
class GuardRulesTest {

    @Test
    fun fullScreenAppsLeftOpenWhenPullingAwayGiveWayToHome() {
        assertTrue(ParkedOnlyRules.mustLeave(Packages.PLAY_STORE, moving = true))
        assertTrue(ParkedOnlyRules.mustLeave(Packages.YT_MUSIC, moving = true))
        assertTrue(ParkedOnlyRules.mustLeave(Packages.GOOGLE_MAPS, moving = true))
        // Driving interfaces (owner decision A12/B11/B12), our own screens, the stock launcher, system UI.
        for (pkg in listOf(Packages.WAZE, Packages.ZLINK, Packages.SELF, Packages.STOCK_LAUNCHER, "com.android.systemui")) {
            assertFalse(pkg, ParkedOnlyRules.mustLeave(pkg, moving = true))
        }
        assertFalse("parked: anything goes", ParkedOnlyRules.mustLeave(Packages.PLAY_STORE, moving = false))
        assertFalse("unknown top task: leave it alone", ParkedOnlyRules.mustLeave(null, moving = true))
    }

    @Test
    fun aSpoofedZlinkStatusCanPullHomeOverCarPlayAtMostOncePerFiveMinutes() {
        assertTrue(ControlRules.maySendBack(0, null))
        assertFalse(ControlRules.maySendBack(ControlRules.ZLINK_SEND_BACK_MIN_INTERVAL_MS - 1, 0))
        assertTrue(ControlRules.maySendBack(ControlRules.ZLINK_SEND_BACK_MIN_INTERVAL_MS, 0))
    }

    @Test
    fun threeCrashesInTwoMinutesTripSafeModeForThatBuildOnly() {
        var s = CrashGuard.State()
        s = CrashGuard.afterCrash(s, "b1", "boot1", 10_000)
        s = CrashGuard.afterCrash(s, "b1", "boot1", 40_000)
        assertFalse(CrashGuard.isTripped(s, "b1"))
        s = CrashGuard.afterCrash(s, "b1", "boot1", 90_000)
        assertTrue(CrashGuard.isTripped(s, "b1"))
        // It stays tripped for that APK (also after a reboot)...
        assertTrue(CrashGuard.isTripped(CrashGuard.afterCrash(s, "b1", "boot2", 5_000), "b1"))
        // ...and a different APK starts clean.
        assertFalse(CrashGuard.isTripped(s, "b2"))
        assertEquals(1, CrashGuard.afterCrash(s, "b2", "boot1", 100_000).times.size)
    }

    @Test
    fun crashesSpreadOutOrAcrossBootsDontTripIt() {
        var s = CrashGuard.State()
        for (t in listOf(0L, 100_000L, 200_000L, 300_000L)) s = CrashGuard.afterCrash(s, "b1", "boot1", t)
        assertFalse("never 3 within 120 s", CrashGuard.isTripped(s, "b1"))
        var b = CrashGuard.State()
        b = CrashGuard.afterCrash(b, "b1", "boot1", 1_000)
        b = CrashGuard.afterCrash(b, "b1", "boot1", 2_000)
        b = CrashGuard.afterCrash(b, "b1", "boot2", 3_000) // elapsed time restarts with each boot
        assertFalse(CrashGuard.isTripped(b, "b1"))
    }
}
