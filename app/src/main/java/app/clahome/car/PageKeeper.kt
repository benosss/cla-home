package app.clahome.car

import app.clahome.core.Clock
import app.clahome.core.Navigator
import app.clahome.core.Page
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the page across a KEYCODE_HOME that the stock launcher injects on its own (REQUIREMENTS G4: after
 * the original screen you're back on the exact page you were on).
 *
 * The HomeActivity delegate should ignore a HOME intent while [app.clahome.core.StockHooks.isInjectedHomeExpected];
 * this is the car side's safety net for when it doesn't: if the page jumps to HOME inside the window, the page
 * from before the command is restored. Under the original screen layer (or behind a stock screen) nothing of
 * this is visible.
 */
internal class PageKeeper(
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val navigator: () -> Navigator,
) {
    private val lock = Any()
    private var job: Job? = null
    private var untilMs = Long.MIN_VALUE

    /** A stock command that injects HOME was just sent; keep the current page until [untilMs]. */
    fun keepUntil(untilMs: Long) {
        synchronized(lock) {
            this.untilMs = maxOf(this.untilMs, untilMs)
            if (job?.isActive == true) return // Already keeping the page from before the first command.
            val nav = navigator()
            val keep = nav.page.value
            if (keep == Page.HOME) return
            job = scope.launch { restoreWhileGuarded(nav, keep) }
        }
    }

    private suspend fun restoreWhileGuarded(nav: Navigator, keep: Page) {
        while (true) {
            val left = synchronized(lock) { untilMs } - clock.nowMs()
            if (left <= 0) return
            withTimeoutOrNull(left) {
                nav.page.collect { if (it == Page.HOME) nav.navigate(keep) }
            }
        }
    }
}
