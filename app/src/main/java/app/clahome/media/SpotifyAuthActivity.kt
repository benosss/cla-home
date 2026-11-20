package app.clahome.media

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.clahome.appServices
import app.clahome.media.spotify.Pkce
import app.clahome.media.spotify.SpotifyHandoffImpl
import kotlinx.coroutines.launch

/**
 * Spotify sign-in (Authorization Code + PKCE) in a locked-down WebView, because the unit has no browser.
 * - Top-level navigation is allowed only to https://accounts.spotify.com; everything else is blocked, so
 *   JavaScript only ever runs for that origin.
 * - No file/content access, no JavaScript interfaces, no mixed content, nothing saved.
 * - The clahome://callback redirect is caught here and never leaves the WebView.
 * - Hidden while moving (no keyboard while driving).
 */
class SpotifyAuthActivity : ComponentActivity() {

    private var verifier: String = ""
    private var state: String = ""
    private val phase = mutableStateOf(Phase.SIGN_IN)

    private enum class Phase { SIGN_IN, EXCHANGING, DONE, FAILED, UNAVAILABLE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        verifier = savedInstanceState?.getString(KEY_VERIFIER) ?: Pkce.newVerifier()
        state = savedInstanceState?.getString(KEY_STATE) ?: Pkce.newState()
        val handoff = appServices.spotify as? SpotifyHandoffImpl
        if (handoff == null || !handoff.isConfigured) phase.value = Phase.UNAVAILABLE

        setContent {
            val driving by appServices.driving.state.collectAsStateWithLifecycle()
            Screen(phase.value, moving = driving.moving, onClose = ::finish) { WebContainer() }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Short-lived and only useful with the matching redirect; no tokens are ever kept here.
        outState.putString(KEY_VERIFIER, verifier)
        outState.putString(KEY_STATE, state)
    }

    @Composable
    private fun WebContainer() {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                createWebView(ctx) ?: android.widget.FrameLayout(ctx).also { phase.value = Phase.UNAVAILABLE }
            },
            // Removed while moving and when the activity goes away: never leak a WebView.
            onRelease = { (it as? WebView)?.destroy() },
        )
    }

    @SuppressLint("SetJavaScriptEnabled") // Needed by the Spotify login page; only that origin can load.
    private fun createWebView(ctx: android.content.Context): WebView? {
        val view = try {
            WebView(ctx)
        } catch (e: RuntimeException) {
            Log.w(TAG, "No WebView provider: ${e.javaClass.simpleName}")
            return null
        }
        WebView.setWebContentsDebuggingEnabled(false)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            @Suppress("DEPRECATION")
            saveFormData = false
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                if (request.isForMainFrame) !allow(request.url) else false
        }
        val clientId = app.clahome.BuildConfig.SPOTIFY_CLIENT_ID
        if (clientId.isEmpty()) return view
        view.loadUrl(Pkce.authorizeUrl(clientId, verifier, state))
        return view
    }

    /** Returns true if the WebView may load [url] itself. */
    private fun allow(url: Uri): Boolean {
        if (url.scheme == "clahome" && url.host == "callback") {
            onCallback(url)
            return false
        }
        return url.scheme == "https" && url.host == ALLOWED_HOST
    }

    private fun onCallback(url: Uri) {
        val code = url.getQueryParameter("code")
        if (url.getQueryParameter("state") != state || code.isNullOrEmpty()) {
            phase.value = Phase.FAILED
            return
        }
        val handoff = appServices.spotify as? SpotifyHandoffImpl ?: return
        phase.value = Phase.EXCHANGING
        lifecycleScope.launch {
            phase.value = if (handoff.completeSignIn(code, verifier)) Phase.DONE else Phase.FAILED
            if (phase.value == Phase.DONE) finish()
        }
    }

    @Composable
    private fun Screen(phase: Phase, moving: Boolean, onClose: () -> Unit, web: @Composable () -> Unit) {
        val d = LocalDensity.current
        fun px(n: Int) = with(d) { n.toDp() }
        fun sp(n: Int) = with(d) { n.toSp() }
        Column(Modifier.fillMaxSize().background(Color(0xFF060608)).padding(px(24))) {
            Row(Modifier.fillMaxWidth().height(px(88)), verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    "Spotify account",
                    style = TextStyle(color = Color.White, fontSize = sp(34), fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier
                        .size(px(84))
                        .background(Color(0x12FFFFFF), RoundedCornerShape(px(24)))
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText("✕", style = TextStyle(color = Color.White, fontSize = sp(34)))
                }
            }
            Spacer(Modifier.height(px(16)))
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0xDB111115), RoundedCornerShape(px(28)))
                    .border(px(1), Color(0x14FFFFFF), RoundedCornerShape(px(28))),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    phase == Phase.UNAVAILABLE -> Message("Spotify sign-in isn't set up in this build")
                    moving -> Message("Sign in when parked")
                    phase == Phase.EXCHANGING -> Message("Signing in…")
                    phase == Phase.FAILED -> Message("Sign-in didn't complete. Close and try again.")
                    else -> web()
                }
            }
        }
    }

    @Composable
    private fun Message(text: String) {
        val d = LocalDensity.current
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            BasicText(text, style = TextStyle(color = Color(0xFFA1A1A6), fontSize = with(d) { 30.toSp() }))
        }
    }

    private companion object {
        const val TAG = "SpotifyAuth"
        const val ALLOWED_HOST = "accounts.spotify.com"
        const val KEY_VERIFIER = "pkce_verifier"
        const val KEY_STATE = "pkce_state"
    }
}
