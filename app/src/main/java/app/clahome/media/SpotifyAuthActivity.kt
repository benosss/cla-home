package app.clahome.media

import android.annotation.SuppressLint
import android.os.Bundle
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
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
import app.clahome.media.spotify.SignInPolicy
import app.clahome.media.spotify.SignInWebData
import app.clahome.media.spotify.SpotifyHandoffImpl
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/**
 * Spotify sign-in (Authorization Code + PKCE, redirect `clahome://callback`) in a locked-down WebView, because the
 * unit has no browser. The rules are in [SignInPolicy]:
 * - Top-level navigation only to Spotify's account hosts over HTTPS, so JavaScript only runs for them.
 * - Every request must be HTTPS (or inline data); no file/content access, no JavaScript interfaces, no mixed
 *   content, no form data saved, no remote debugging, page console output never reaches logcat.
 * - The clahome://callback redirect is caught here (state checked) and never leaves the WebView.
 * - Cookies and web storage are wiped when sign-in completes: only the encrypted OAuth tokens remain.
 * - Hidden while moving (no keyboard while driving, REQUIREMENTS A12).
 */
class SpotifyAuthActivity : ComponentActivity() {

    private var verifier: String = ""
    private var state: String = ""
    private val phase = mutableStateOf(Phase.SIGN_IN)

    private enum class Phase { SIGN_IN, EXCHANGING, DONE, CANCELLED, FAILED, UNAVAILABLE, OLD_WEBVIEW }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        verifier = savedInstanceState?.getString(KEY_VERIFIER) ?: Pkce.newVerifier()
        state = savedInstanceState?.getString(KEY_STATE) ?: Pkce.newState()
        val handoff = appServices.spotify as? SpotifyHandoffImpl
        if (handoff == null || !handoff.isConfigured) {
            phase.value = Phase.UNAVAILABLE
        } else if (!SignInPolicy.webViewSupported(webViewVersion())) {
            // An old system WebView renders the login inside our (platform-signed) app: refuse, ask for an update.
            phase.value = Phase.OLD_WEBVIEW
        }

        setContent {
            val driving by appServices.driving.state.collectAsStateWithLifecycle()
            Screen(phase.value, moving = driving.moving, onClose = ::finish) { WebContainer() }
        }
    }

    /** Leaving the screen any way (✕, back, cancel, a failed sign-in) never leaves Spotify's web session behind. */
    override fun onDestroy() {
        if (isFinishing) SignInWebData.clear()
        super.onDestroy()
    }

    private fun webViewVersion(): String? = runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()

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
            // Removed while moving and when the activity goes away: never leak a WebView or its data.
            onRelease = { view ->
                (view as? WebView)?.apply {
                    stopLoading()
                    clearHistory()
                    clearCache(true)
                    destroy()
                }
            },
        )
    }

    @SuppressLint("SetJavaScriptEnabled") // Needed by the Spotify login page; only Spotify's account hosts can load.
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
            cacheMode = WebSettings.LOAD_NO_CACHE
            @Suppress("DEPRECATION")
            saveFormData = false
            @Suppress("DEPRECATION")
            savePassword = false
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                return when (SignInPolicy.navigation(url, request.isForMainFrame)) {
                    SignInPolicy.Decision.ALLOW -> false
                    SignInPolicy.Decision.BLOCK -> true
                    SignInPolicy.Decision.CALLBACK -> {
                        onCallback(url)
                        true
                    }
                }
            }

            // Every request: nothing but HTTPS (or inline data), and main-frame documents (form POSTs included, which
            // skip shouldOverrideUrlLoading) only from Spotify's account hosts.
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (SignInPolicy.request(request.url.toString(), request.isForMainFrame)) null else blocked()
        }
        // Page console messages can contain URLs (with the client id or the code): keep them out of logcat.
        view.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
        }
        val clientId = app.clahome.BuildConfig.SPOTIFY_CLIENT_ID
        if (clientId.isEmpty()) return view
        view.loadUrl(Pkce.authorizeUrl(clientId, verifier, state))
        return view
    }

    private fun blocked() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun onCallback(url: String) {
        if (phase.value != Phase.SIGN_IN) return
        when (val result = SignInPolicy.parseCallback(url, state)) {
            is SignInPolicy.Callback.Code -> exchange(result.code)
            is SignInPolicy.Callback.Denied -> {
                phase.value = Phase.CANCELLED
                SignInWebData.clear()
            }
            SignInPolicy.Callback.StateMismatch, SignInPolicy.Callback.Invalid -> {
                phase.value = Phase.FAILED
                SignInWebData.clear()
            }
        }
    }

    private fun exchange(code: String) {
        val handoff = appServices.spotify as? SpotifyHandoffImpl ?: return
        phase.value = Phase.EXCHANGING
        lifecycleScope.launch {
            val ok = try {
                handoff.completeSignIn(code, verifier)
            } finally {
                // Only the encrypted OAuth tokens are kept; the web session goes either way, even if this screen is
                // closed mid-exchange (the clear itself can't be cancelled).
                withContext(NonCancellable) { SignInWebData.clear() }
            }
            phase.value = if (ok) Phase.DONE else Phase.FAILED
            if (ok) finish()
        }
    }

    @Composable
    private fun Screen(phase: Phase, moving: Boolean, onClose: () -> Unit, web: @Composable () -> Unit) {
        val d = LocalDensity.current
        fun px(n: Int) = with(d) { n.toDp() }
        fun sp(n: Int) = with(d) { n.toSp() }
        Column(Modifier.fillMaxSize().background(Color(0xFF060608)).padding(px(24))) {
            Row(Modifier.fillMaxWidth().height(px(88)), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    BasicText(
                        "Spotify account",
                        style = TextStyle(color = Color.White, fontSize = sp(34), fontWeight = FontWeight.SemiBold),
                    )
                    BasicText(
                        "Sign in with your email and password, or the code Spotify emails you. Google, Apple and Facebook sign-in don't work here.",
                        style = TextStyle(color = Color(0xFFA1A1A6), fontSize = sp(22)),
                    )
                }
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
                    phase == Phase.OLD_WEBVIEW -> Message("Update Android System WebView first (Play Store), then try again")
                    moving -> Message("Sign in when parked")
                    phase == Phase.EXCHANGING -> Message("Signing in…")
                    phase == Phase.CANCELLED -> Message("Sign-in was cancelled. Close and try again.")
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
        const val KEY_VERIFIER = "pkce_verifier"
        const val KEY_STATE = "pkce_state"
    }
}
