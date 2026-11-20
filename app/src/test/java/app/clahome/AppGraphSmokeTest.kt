package app.clahome

import app.clahome.core.CallState
import app.clahome.core.CarState
import app.clahome.core.Page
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

    @Test
    fun lazyFlowsBuildWithoutCycles() {
        val graph = (RuntimeEnvironment.getApplication() as ClaHomeApp).graph
        // Each of these builds a derived flow over other services (stateIn on first access).
        assertNotNull(graph.driving.state.value)
        assertNotNull(graph.inputRouter.context.value)
        assertNotNull(graph.connectivity.state.value)
        assertEquals(null, graph.media.state.value)
        assertEquals(CarState(), graph.carData.state.value)
        assertEquals(CallState.Idle, graph.calls.state.value)
        assertEquals(Page.HOME, graph.navigator.page.value)
    }
}
