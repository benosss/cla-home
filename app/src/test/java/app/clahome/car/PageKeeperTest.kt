package app.clahome.car

import app.clahome.core.Clock
import app.clahome.core.Navigator
import app.clahome.core.Page
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PageKeeperTest {

    private class Nav(start: Page) : Navigator {
        override val page = MutableStateFlow(start)
        override fun navigate(page: Page) {
            this.page.value = page
        }
        override fun back(): Boolean = false
    }

    @Test
    fun theInjectedHomeDoesNotLoseThePage() = runTest {
        val nav = Nav(Page.CAR)
        val keeper = PageKeeper(backgroundScope, Clock { testScheduler.currentTime }) { nav }
        keeper.keepUntil(testScheduler.currentTime + 2_500)
        runCurrent()
        // The stock MainService injects KEYCODE_HOME; the delegate (without the guard) navigates Home.
        nav.navigate(Page.HOME)
        runCurrent()
        assertEquals(Page.CAR, nav.page.value)
        // A deliberate page change inside the window is kept.
        nav.navigate(Page.MEDIA)
        runCurrent()
        assertEquals(Page.MEDIA, nav.page.value)
        // After the window, Home is Home again.
        advanceTimeBy(3_000)
        runCurrent()
        nav.navigate(Page.HOME)
        runCurrent()
        assertEquals(Page.HOME, nav.page.value)
    }

    @Test
    fun nothingToKeepOnHome() = runTest {
        val nav = Nav(Page.HOME)
        val keeper = PageKeeper(backgroundScope, Clock { testScheduler.currentTime }) { nav }
        keeper.keepUntil(testScheduler.currentTime + 2_500)
        nav.navigate(Page.HOME)
        runCurrent()
        assertEquals(Page.HOME, nav.page.value)
    }

    @Test
    fun overlappingGuardsKeepTheFirstPageAndExtend() = runTest {
        val nav = Nav(Page.SETTINGS)
        val keeper = PageKeeper(backgroundScope, Clock { testScheduler.currentTime }) { nav }
        keeper.keepUntil(testScheduler.currentTime + 1_000)
        runCurrent()
        nav.navigate(Page.HOME)
        runCurrent()
        keeper.keepUntil(testScheduler.currentTime + 4_000) // e.g. priming, then the command itself
        advanceTimeBy(2_000)
        runCurrent()
        nav.navigate(Page.HOME)
        runCurrent()
        assertEquals(Page.SETTINGS, nav.page.value)
    }
}
