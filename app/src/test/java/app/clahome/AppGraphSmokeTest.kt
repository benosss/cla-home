package app.clahome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Catches broken wiring (e.g. lazy-init cycles between modules) without starting anything. */
@RunWith(RobolectricTestRunner::class)
class AppGraphSmokeTest {

    @Test
    fun everyServiceBuilds() {
        val graph = (RuntimeEnvironment.getApplication() as ClaHomeApp).graph
        val services = listOf(
            graph.overlays, graph.carData, graph.input, graph.inputRouter, graph.calls, graph.driving,
            graph.stockLauncher, graph.stockEvents, graph.media, graph.visualizer, graph.spotify,
            graph.connectivity, graph.weather, graph.waze, graph.nextTurn, graph.navigator,
        )
        services.forEach { assertNotNull(it) }
        assertEquals(false, graph.homeVisible.value)
    }
}
