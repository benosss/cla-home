@file:Suppress("UNUSED_PARAMETER") // Stub factories ignore the graph; remove with the stubs.

package app.clahome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.clahome.core.AppServices
import app.clahome.core.Navigator
import app.clahome.core.Page
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * UI area factory (owner: UI builder). Replace the stub internals; keep the signatures,
 * they are what AppGraph and HomeActivity call.
 */
object UiModule {

    fun navigator(graph: AppServices): Navigator = StubNavigator()

    /** HomeActivity's whole content. */
    @Composable
    fun Root(graph: AppServices) {
        val page by graph.navigator.page.collectAsStateWithLifecycle()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF060608)),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = "CLA Home · ${page.name.lowercase()}",
                style = TextStyle(color = Color.White, fontSize = 40.sp),
            )
        }
    }
}

private class StubNavigator : Navigator {
    private val _page = MutableStateFlow(Page.HOME)
    override val page: StateFlow<Page> = _page.asStateFlow()

    override fun navigate(page: Page) {
        _page.value = page
    }

    override fun back(): Boolean {
        val parent = when (_page.value) {
            Page.HOME -> return false
            Page.SPOTIFY_SIGN_IN -> Page.SETTINGS
            Page.SETTINGS -> Page.APPS
            else -> Page.HOME
        }
        _page.value = parent
        return true
    }
}
