package app.clahome.media

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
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
import app.clahome.media.spotify.BrowserSignIn
import app.clahome.media.spotify.PendingBrowserSignIn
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
 *
 * A system WebView older than Chromium [SignInPolicy.MIN_WEBVIEW_MAJOR] never loads the login. Some ROMs ship an AOSP
 * WebView Play Store can't update, so the sign-in then runs in Google Chrome instead ([BrowserSignIn]): the same
 * PKCE request opens in Chrome (straight away when the screen opens parked, and again from "Sign in with Chrome"),
 * and Chrome's `clahome://callback` redirect comes back through [SpotifyCallbackActivity], which checks the state and
 * hands the code to this screen in memory. This screen then exchanges it exactly like the WebView callback and
 * finishes, leaving Home (signed in) in front of Chrome. Chrome missing, turned off or older than the same floor:
 * the screen says so and opens Chrome's Play Store page.
 */
class SpotifyAuthActivity : ComponentActivity() {

    private var verifier: String = ""
    private var state: String = ""
    private val phase = mutableStateOf(Phase.SIGN_IN)
    private val chrome = mutableStateOf(BrowserSignIn.Chrome.READY)

    /**
     * SIGN_IN is the WebView. With an old WebView: CHROME (the login runs in Chrome, which we can open again) or
     * NEED_CHROME (Chrome missing, off or too old: [chrome] says which).
     */
    private enum class Phase { SIGN_IN, EXCHANGING, DONE, CANCELLED, FAILED, EXPIRED, UNAVAILABLE, CHROME, NEED_CHROME }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        verifier = savedInstanceState?.getString(KEY_VERIFIER) ?: Pkce.newVerifier()
        state = savedInstanceState?.getString(KEY_STATE) ?: Pkce.newState()
        val handoff = appServices.spotify as? SpotifyHandoffImpl
        if (handoff == null || !handoff.isConfigured) {
            phase.value = Phase.UNAVAILABLE
        } else if (!SignInPolicy.webViewSupported(webViewVersion())) {
            // An old system WebView would render the login inside our (platform-signed) app: never. Chrome instead.
            checkChrome()
            val fromBrowser = intent?.getBooleanExtra(EXTRA_BROWSER_RESULT, false) == true
            if (phase.value == Phase.CHROME && savedInstanceState == null && !fromBrowser) {
                openChrome() // the owner already tapped "Sign in": no second tap
            }
        }
        if (phase.value != Phase.UNAVAILABLE) takeBrowserResult()

        setContent {
            val driving by appServices.driving.state.collectAsStateWithLifecycle()
            Screen(
                phase.value,
                chrome.value,
                moving = driving.moving,
                onClose = ::finish,
                onOpenChrome = ::openChrome,
                onOpenStore = ::openChromeStore,
            ) { WebContainer() }
        }
    }

    /** Chrome's redirect, handed over by [SpotifyCallbackActivity] while this screen is open. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (phase.value != Phase.UNAVAILABLE) takeBrowserResult()
    }

    /** Back from the Play Store: Chrome may be installed, updated or turned on now. */
    override fun onResume() {
        super.onResume()
        if (phase.value == Phase.CHROME || phase.value == Phase.NEED_CHROME) checkChrome()
    }

    private fun checkChrome() {
        chrome.value = BrowserSignIn.chrome(packageManager)
        phase.value = if (chrome.value == BrowserSignIn.Chrome.READY) Phase.CHROME else Phase.NEED_CHROME
    }

    /**
     * Opens the PKCE authorize page in Chrome: the pending sign-in if one is live (so a tab already opened for it
     * keeps working), else this screen's state and verifier. Never while moving (A12).
     */
    private fun openChrome() {
        if (phase.value != Phase.CHROME || appServices.driving.state.value.moving) return
        val clientId = app.clahome.BuildConfig.SPOTIFY_CLIENT_ID
        if (clientId.isEmpty()) {
            phase.value = Phase.UNAVAILABLE
            return
        }
        val request = BrowserSignIn.pending.start(newState = { state }, newVerifier = { verifier })
        try {
            startActivity(BrowserSignIn.authorizeIntent(Pkce.authorizeUrl(clientId, request.verifier, request.state), packageName))
        } catch (e: RuntimeException) {
            Log.w(TAG, "Chrome not opened: ${e.javaClass.simpleName}")
            chrome.value = BrowserSignIn.Chrome.MISSING
            phase.value = Phase.NEED_CHROME
        }
    }

    private fun openChromeStore() {
        try {
            startActivity(BrowserSignIn.chromeStoreIntent())
        } catch (e: RuntimeException) {
            Log.w(TAG, "Play Store not opened: ${e.javaClass.simpleName}")
        }
    }

    /** A redirect [SpotifyCallbackActivity] already matched to the pending browser sign-in. */
    private fun takeBrowserResult() {
        when (val result = BrowserSignIn.pending.takeResult()) {
            null -> Unit
            is PendingBrowserSignIn.Outcome.Code -> if (phase.value != Phase.EXCHANGING) exchange(result.code, result.verifier)
            is PendingBrowserSignIn.Outcome.Denied -> phase.value = Phase.CANCELLED
            PendingBrowserSignIn.Outcome.Expired -> phase.value = Phase.EXPIRED
            else -> phase.value = Phase.FAILED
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
        // Belt and braces: an old WebView never loads Spotify's login, whatever the screen's phase.
        if (clientId.isEmpty() || !SignInPolicy.webViewSupported(webViewVersion())) return view
        view.loadUrl(Pkce.authorizeUrl(clientId, verifier, state))
        return view
    }

    private fun blocked() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun onCallback(url: String) {
        if (phase.value != Phase.SIGN_IN) return
        when (val result = SignInPolicy.parseCallback(url, state)) {
            is SignInPolicy.Callback.Code -> exchange(result.code, verifier)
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

    private fun exchange(code: String, verifier: String) {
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
    private fun Screen(
        phase: Phase,
        chrome: BrowserSignIn.Chrome,
        moving: Boolean,
        onClose: () -> Unit,
        onOpenChrome: () -> Unit,
        onOpenStore: () -> Unit,
        web: @Composable () -> Unit,
    ) {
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
                        if (phase == Phase.CHROME || phase == Phase.NEED_CHROME) {
                            "This unit's built-in browser is too old for Spotify's sign-in, so it runs in Google Chrome."
                        } else {
                            "Sign in with your email and password, or the code Spotify emails you. Google, Apple and Facebook sign-in don't work here."
                        },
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
                    moving -> Message("Sign in when parked")
                    phase == Phase.CHROME -> Message(
                        "Sign in to Spotify in Chrome. You come back here when it's done.",
                        action = "Sign in with Chrome",
                        onAction = onOpenChrome,
                    )
                    phase == Phase.NEED_CHROME -> Message(
                        when (chrome) {
                            BrowserSignIn.Chrome.DISABLED -> "Turn Google Chrome back on (Play Store), then try again"
                            BrowserSignIn.Chrome.TOO_OLD -> "Update Google Chrome from the Play Store, then try again"
                            else -> "Install Google Chrome from the Play Store, then try again"
                        },
                        action = "Open Play Store",
                        onAction = onOpenStore,
                    )
                    phase == Phase.EXCHANGING -> Message("Signing in…")
                    phase == Phase.CANCELLED -> Message("Sign-in was cancelled. Close and try again.")
                    phase == Phase.FAILED -> Message("Sign-in didn't complete. Close and try again.")
                    phase == Phase.EXPIRED -> Message("Sign-in took too long. Close and try again.")
                    phase == Phase.SIGN_IN -> web()
                    // DONE: finishing. Never put the WebView back here (it may be the old one the Chrome path avoids).
                    else -> Message("Signed in")
                }
            }
        }
    }

    @Composable
    private fun Message(text: String, action: String? = null, onAction: () -> Unit = {}) {
        val d = LocalDensity.current
        fun px(n: Int) = with(d) { n.toDp() }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            BasicText(text, style = TextStyle(color = Color(0xFFA1A1A6), fontSize = with(d) { 30.toSp() }))
            if (action != null) {
                Spacer(Modifier.height(px(32)))
                Box(
                    Modifier
                        .height(px(96))
                        .background(Color(0xFF1ED760), RoundedCornerShape(px(48)))
                        .clickable(onClick = onAction)
                        .padding(horizontal = px(48)),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        action,
                        style = TextStyle(color = Color(0xFF060608), fontSize = with(d) { 30.toSp() }, fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }

    internal companion object {
        private const val TAG = "SpotifyAuth"
        private const val KEY_VERIFIER = "pkce_verifier"
        private const val KEY_STATE = "pkce_state"
        private const val EXTRA_BROWSER_RESULT = "browser_result"

        /**
         * Brings this screen (in Home's task) back over Chrome after [SpotifyCallbackActivity] matched a redirect.
         * Carries no code or state: the result waits in [BrowserSignIn.pending].
         */
        fun browserResultIntent(context: Context): Intent =
            Intent(context, SpotifyAuthActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_BROWSER_RESULT, true)
    }
}
