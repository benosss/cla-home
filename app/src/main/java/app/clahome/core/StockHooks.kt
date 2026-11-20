package app.clahome.core

import kotlinx.coroutines.flow.StateFlow

/**
 * Side effects of the stock launcher that other areas must cooperate with. The car area's
 * [StockLauncher] implements this; consumers use `graph.stockLauncher as? StockHooks` so fakes and
 * stubs don't have to.
 *
 * Why it exists (all verified in the decompiled stock launcher, see docs/car-data.md):
 * - Every `changeMenu` command that opens a stock screen (`main_original`, `main_radio`, `main_phone`,
 *   `main_setting`, `media_bluetoothmusic`, ...) makes the stock MainService inject KEYCODE_HOME first
 *   (`MainService` message 1036). We are the default HOME, so that key re-launches HomeActivity. It is not
 *   the user asking for Home: the page must stay where it was (REQUIREMENTS G4).
 * - `main_close_screen` switches the backlight off through the MCU but does not set the stock
 *   launcher's own "screen closed" flag, so nothing in the stock OS wakes the screen again: we must.
 */
interface StockHooks {
    /**
     * True for a short window after we sent a command that makes the stock launcher inject KEYCODE_HOME.
     * The HomeActivity delegate must not navigate to [Page.HOME] for a HOME intent while this is true.
     */
    fun isInjectedHomeExpected(): Boolean

    /** The screen was switched off with `main_close_screen` and not switched on again yet. */
    val screenOff: StateFlow<Boolean>

    /**
     * Switches the screen back on if we switched it off; otherwise does nothing. Call it on any user touch
     * while [screenOff] (the car keys, incoming calls and safety alerts already call it). Main-thread safe,
     * idempotent, returns at once.
     */
    fun wakeScreen()

    /**
     * Why the stock launcher's MainService (CAN/MCU link, BT, radio) is probably not running and we stopped trying to
     * start it, for diagnostics; null while all is well. Plain text, never secret.
     */
    val stockServiceProblem: StateFlow<String?> get() = NO_PROBLEM

    companion object {
        private val NO_PROBLEM: StateFlow<String?> = kotlinx.coroutines.flow.MutableStateFlow(null)
    }
}
