package app.clahome.core

import kotlinx.coroutines.flow.StateFlow

/** Screens of the Home activity. The first five are the left rail, in rail order. */
enum class Page(val onRail: Boolean) {
    HOME(true),
    MEDIA(true),
    PHONE(true),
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
