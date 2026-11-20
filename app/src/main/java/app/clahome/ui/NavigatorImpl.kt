package app.clahome.ui

import app.clahome.core.Navigator
import app.clahome.core.Page
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class NavigatorImpl : Navigator {
    private val _page = MutableStateFlow(Page.HOME)
    override val page: StateFlow<Page> = _page.asStateFlow()

    override fun navigate(page: Page) {
        _page.value = page
    }

    override fun back(): Boolean {
        _page.value = parentOf(_page.value) ?: return false
        return true
    }

    /** Knob slide: the neighbouring rail page (pages off the rail count as their rail parent). */
    fun railNeighbour(delta: Int): Page = railNeighbour(_page.value, delta)

    companion object {
        /** The rail page [delta] steps from [page] (pages off the rail count as their rail parent), clamped. */
        fun railNeighbour(page: Page, delta: Int): Page {
            val i = Page.rail.indexOf(railPageOf(page))
            return Page.rail[(i + delta).coerceIn(0, Page.rail.lastIndex)]
        }

        fun parentOf(page: Page): Page? = when (page) {
            Page.HOME -> null
            Page.SPOTIFY_SIGN_IN -> Page.SETTINGS
            Page.SETTINGS -> Page.APPS
            else -> Page.HOME
        }

        fun railPageOf(page: Page): Page = if (page.onRail) page else railPageOf(parentOf(page) ?: Page.HOME)
    }
}
