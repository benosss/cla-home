package app.clahome.system.diag

import app.clahome.core.CallState
import app.clahome.core.Maneuver
import app.clahome.core.NextTurn
import app.clahome.core.Page
import app.clahome.ui.FakeServices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.PrintWriter
import java.io.StringWriter

/**
 * The whole dump path (graph → snapshot → text) against the fake graph, with PII in every source the graph has:
 * the caller, the phone's name, the track, the next-turn street and a fake Send-to-CLA URL. None of it may reach the
 * dump (REQUIREMENTS I1, I4).
 */
@RunWith(RobolectricTestRunner::class)
class DiagnosticsCollectorAndroidTest {

    private val app = RuntimeEnvironment.getApplication()
    private val topic = "fake_topic_for_tests_0123456789a"

    private fun dump(graph: FakeServices): String {
        val text = StringWriter()
        DiagnosticsCollector.dump(app, graph, arrayOf("--no-frames"), PrintWriter(text))
        return text.toString()
    }

    @Test
    fun theDumpCarriesStatesNotPeopleOrPlaces() {
        val graph = FakeServices(app)
        graph.publishUrl = "https://ntfy.sh/$topic"
        graph.call.value = CallState.Active("Alex Morgan", "+44 7700 900123", graph.now - 5_000)
        graph.turn.value = NextTurn(Maneuver.RIGHT, "300 m", "Fake Street", graph.now)
        val out = dump(graph)

        assertTrue(out, out.startsWith(DiagnosticsDump.HEADER))
        assertTrue(out, out.contains("\ncall: active\n"))
        assertTrue(out, out.contains("\nnextTurn: shown\n"))
        assertTrue(out, out.contains("\nrelay.state: LISTENING\n"))
        assertTrue(out, out.contains("\nmedia.package: com.spotify.music\n"))
        assertTrue(out, out.contains("\ncar.frames: unavailable (skipped (--no-frames))\n"))
        assertTrue(out, out.contains("\napp.sdk: 28\n"))
        for (bad in listOf(topic, "ntfy.sh", "Alex Morgan", "7700 900123", "iPhone", "Glass Harbour", "Aster Vale", "Fake Street", "300 m")) {
            assertFalse("'$bad' leaked into the dump", out.contains(bad))
        }
    }

    @Test
    fun setupCodeIsPossibleOnSettingsUntilTheUiReportsIt() {
        val graph = FakeServices(app)
        graph.navigator.navigate(Page.SETTINGS)
        try {
            assertTrue(dump(graph).contains("\nsetupCode: possible\n"))
            SetupCodeReport.report(true)
            assertTrue(dump(graph).contains("\nsetupCode: revealed\n"))
            SetupCodeReport.report(false)
            assertTrue(dump(graph).contains("\nsetupCode: hidden\n"))
        } finally {
            SetupCodeReport.clear()
        }
        graph.navigator.navigate(Page.HOME)
        assertEquals("hidden", dump(graph).lines().first { it.startsWith("setupCode: ") }.removePrefix("setupCode: "))
    }
}
