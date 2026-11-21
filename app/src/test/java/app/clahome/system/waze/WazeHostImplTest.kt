package app.clahome.system.waze

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.util.Log
import app.clahome.core.Packages
import app.clahome.core.WazeStrategy
import app.clahome.ui.FakeServices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog
import java.time.ZoneOffset

/** The host's full-screen, search and diagnostics paths (no ActivityView under Robolectric: the plain launch). */
@RunWith(RobolectricTestRunner::class)
class WazeHostImplTest {

    private val app: Application = RuntimeEnvironment.getApplication()
    private var now = 45_296_000L // 12:34:56 UTC

    @Before
    fun setUp() {
        ShadowLog.clear()
    }

    private fun host() = WazeHostImpl(FakeServices(app), WazeEventLog(wallClockMs = { now }, zone = { ZoneOffset.UTC }))

    private fun installWaze() {
        val info = PackageInfo().apply {
            packageName = Packages.WAZE
            applicationInfo = ApplicationInfo().apply { packageName = Packages.WAZE }
        }
        shadowOf(app.packageManager).installPackage(info)
        shadowOf(app.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(Packages.WAZE),
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = Packages.WAZE
                    name = "${Packages.WAZE}.Main"
                    applicationInfo = info.applicationInfo
                }
            },
        )
    }

    @Test
    fun searchOpensWazeFullScreenOnTheMainDisplay() {
        installWaze()
        val host = host()
        host.setPreferredStrategy(WazeStrategy.ACTIVITY_VIEW) // falls to the tile here: no multi-display feature
        host.openSearch()
        val started = shadowOf(app).nextStartedActivityForResult
        assertEquals(Packages.WAZE, started.intent.`package` ?: started.intent.component?.packageName)
        assertTrue(started.intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        val options = started.options!!
        assertEquals(0, options.getInt("android.activity.launchDisplayId", -1)) // Display.DEFAULT_DISPLAY
        assertEquals(1, options.getInt("android.activity.windowingMode")) // WINDOWING_MODE_FULLSCREEN
        assertTrue(host.diagnostics.value.log.last().endsWith("Search: opening Waze full screen"))
    }

    @Test
    fun theDiagnosticsKeepTheLastTenEventsStamped() {
        val host = host()
        repeat(14) { i ->
            now += 1_000
            host.log("event $i")
        }
        val log = host.diagnostics.value.log
        assertEquals(10, log.size)
        assertEquals("[12:35:01] event 4", log.first())
        assertEquals("[12:35:10] event 13", log.last())
    }

    @Test
    fun problemsGoToLogcatAsWarningsAndEventsAsInfo() {
        val host = host()
        host.log("Waze start 1 sent to the panel")
        host.warn("Waze not in the panel (no Waze task); start 2 in 2 s")
        val lines = ShadowLog.getLogsForTag("WazeHost")
        assertEquals(Log.INFO, lines.single { it.msg.startsWith("Waze start 1") }.type)
        assertEquals(Log.WARN, lines.single { it.msg.startsWith("Waze not in the panel") }.type)
    }

    @Test
    fun aFailedStrategyIsAWarningAndFallsBack() {
        installWaze()
        val host = host()
        host.onStrategyFailed(WazeStrategy.ACTIVITY_VIEW, "Waze never appeared after 8 starts")
        assertEquals(WazeStrategy.TILE, host.strategy.value)
        assertEquals("ACTIVITY_VIEW: Waze never appeared after 8 starts", host.diagnostics.value.lastError)
        assertTrue(ShadowLog.getLogsForTag("WazeHost").any { it.type == Log.WARN && it.msg.contains("never appeared") })
    }

    @Test
    fun theStrategyWorkingIsLoggedOnceNotOnEveryCheck() {
        val host = host()
        repeat(3) { host.onStrategyWorked(WazeStrategy.ACTIVITY_VIEW) }
        assertEquals(1, host.diagnostics.value.log.count { it.endsWith("ACTIVITY_VIEW is working") })
    }

    @Test
    fun screenMetricsAreTheHeadUnits() {
        val host = host()
        assertEquals(1920 to 720, host.screenSize())
        assertEquals(240, host.densityDpi())
    }

    /** Waze with a MainActivity as the package manager reports it (exported or not, its launch mode). */
    private fun installWazeWithMain(exported: Boolean, launchMode: Int) {
        installWaze()
        shadowOf(app.packageManager).addOrUpdateActivity(
            ActivityInfo().apply {
                packageName = Packages.WAZE
                name = WazeEntry.MAIN_ACTIVITY
                this.exported = exported
                this.launchMode = launchMode
                enabled = true
                applicationInfo = ApplicationInfo().apply { packageName = Packages.WAZE; enabled = true }
            },
        )
    }

    @Test
    fun startsGoStraightToAnExportedSingleTaskMainActivityWithoutTheSplash() {
        installWazeWithMain(exported = true, launchMode = ActivityInfo.LAUNCH_SINGLE_TASK)
        val host = host()
        val intent = host.launchIntent()!!
        assertEquals(WazeEntry.MAIN_ACTIVITY, intent.component?.className)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(host.isDirectEntry(intent))
        host.noteEntry()
        host.noteEntry()
        assertEquals("logged once", 1, host.diagnostics.value.log.count { it.endsWith("Waze entry: MainActivity, no splash") })

        // Refused at runtime (Permission Denial): the launcher activity from then on, logged as a warning.
        host.directEntryRefused("SecurityException")
        val fallback = host.launchIntent()!!
        assertEquals("${Packages.WAZE}.Main", fallback.component?.className)
        assertTrue(ShadowLog.getLogsForTag("WazeHost").any { it.type == Log.WARN && it.msg.contains("MainActivity refused") })
    }

    @Test
    fun aMainActivityThatIsNotExportedMeansTheLauncherActivity() {
        installWazeWithMain(exported = false, launchMode = ActivityInfo.LAUNCH_SINGLE_TASK)
        val host = host()
        val intent = host.launchIntent()!!
        assertEquals("${Packages.WAZE}.Main", intent.component?.className)
        host.noteEntry()
        assertTrue(host.diagnostics.value.log.last().endsWith("Waze entry: launcher activity (MainActivity not exported)"))
    }

    @Test
    fun withoutAMainActivityItIsTheLauncherActivity() {
        installWaze()
        val intent = host().launchIntent()!!
        assertEquals("${Packages.WAZE}.Main", intent.component?.className)
    }
}
