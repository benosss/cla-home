package app.clahome.core

import kotlinx.coroutines.flow.StateFlow

/**
 * Screens of the Home activity. Those with [onRail] are the rail, in rail order. Phone is off the rail (owner,
 * car test 2026-11-23); its page stays reachable (a call, the Phone Bluetooth control) and counts as Home on the rail.
 */
enum class Page(val onRail: Boolean) {
    HOME(true),
    MEDIA(true),
    PHONE(false),
    CAR(true),
    APPS(true),
    SETTINGS(false),
    SPOTIFY_SIGN_IN(false),
    ;

    companion object {
        val rail: List<Page> = entries.filter { it.onRail }
    }
}

/** Page navigation inside HomeActivity. Implemented by the UI builder (UiModule). */
interface Navigator {
    val page: StateFlow<Page>

    fun navigate(page: Page)

    /** Goes one level up. Returns false when already on [Page.HOME]. */
    fun back(): Boolean
}
