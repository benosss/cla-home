package app.clahome.media.spotify

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Browser

/**
 * Spotify sign-in through Google Chrome, for units whose system WebView is older than
 * [SignInPolicy.MIN_WEBVIEW_MAJOR] and can't be updated (the AOSP `com.android.webview` some ROMs ship; Play Store
 * only updates `com.google.android.webview`). The old WebView never loads Spotify's login; Chrome, a current
 * browser, does, and redirects to `clahome://callback`, which `SpotifyCallbackActivity` receives.
 *
 * Same Authorization Code + PKCE request as the WebView ([Pkce.authorizeUrl]: same scopes, a fresh state and
 * verifier). The verifier never leaves this process: Chrome only sees the S256 challenge.
 */
object BrowserSignIn {
    const val CHROME_PACKAGE = "com.android.chrome"
    const val PLAY_STORE_PACKAGE = "com.android.vending"

    /** How long a browser sign-in may take from opening Chrome to the redirect. */
    const val PENDING_TTL_MS = 10 * 60 * 1000L

    enum class Chrome { READY, MISSING, DISABLED, TOO_OLD }

    /**
     * Whether Chrome can run the sign-in. The same floor as the WebView: an old Chromium has known exploitable bugs.
     * An unreadable version counts as too old (unlike the WebView check, nothing else would stop it).
     */
    fun chrome(installed: Boolean, enabled: Boolean, versionName: String?): Chrome {
        if (!installed) return Chrome.MISSING
        if (!enabled) return Chrome.DISABLED
        val major = versionName?.substringBefore('.')?.trim()?.toIntOrNull() ?: return Chrome.TOO_OLD
        return if (major >= SignInPolicy.MIN_WEBVIEW_MAJOR) Chrome.READY else Chrome.TOO_OLD
    }

    fun chrome(pm: PackageManager): Chrome {
        val info = try {
            pm.getPackageInfo(CHROME_PACKAGE, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        } ?: return Chrome.MISSING
        return chrome(installed = true, enabled = info.applicationInfo?.enabled != false, versionName = info.versionName)
    }

    /**
     * Opens [authorizeUrl] in Chrome and nowhere else (never a chooser, never another browser). [appId] makes Chrome
     * reuse the tab it opened for us when the owner taps "Sign in with Chrome" again.
     */
    fun authorizeIntent(authorizeUrl: String, appId: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(authorizeUrl))
            .setPackage(CHROME_PACKAGE)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .putExtra(Browser.EXTRA_APPLICATION_ID, appId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Chrome's Play Store page (install, update or turn it back on). */
    fun chromeStoreIntent(): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$CHROME_PACKAGE"))
            .setPackage(PLAY_STORE_PACKAGE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The single sign-in in flight, in process memory only (survives activity recreation, not process death). */
    val pending = PendingBrowserSignIn { SystemClock.elapsedRealtime() }
}

/**
 * The one browser sign-in in flight. The redirect arrives through an exported activity, so it is untrusted: it counts
 * only if its `state` matches the pending sign-in, within [ttlMs], once. A wrong state leaves the real sign-in
 * pending (a forged redirect can't cancel it); an expired one is dropped.
 *
 * Holds the PKCE verifier and, briefly, the authorization code: neither is ever logged, and [Outcome.Code]'s
 * `toString` hides both. Thread-safe; [clock] is monotonic milliseconds.
 */
class PendingBrowserSignIn(
    private val ttlMs: Long = BrowserSignIn.PENDING_TTL_MS,
    private val clock: () -> Long,
) {
    class Request(val state: String, val verifier: String) {
        override fun toString() = "Request(<redacted>)"
    }

    sealed interface Outcome {
        /** Exchange [code] with [verifier] (the WebView path's `completeSignIn`). */
        class Code(val code: String, val verifier: String) : Outcome {
            override fun toString() = "Code(<redacted>)"
        }

        /** The owner cancelled on Spotify's page (`error=access_denied`) or Spotify reported an error. */
        data class Denied(val error: String) : Outcome

        /** The redirect was for the pending sign-in but came after [ttlMs]. */
        data object Expired : Outcome

        /** Nothing pending: never started, already used, or the process restarted since. */
        data object NoPending : Outcome

        /** Another sign-in's state, or none: possibly forged. The pending sign-in stays. */
        data object StateMismatch : Outcome

        /** Not a `clahome://callback` redirect, or no usable code. */
        data object Invalid : Outcome
    }

    private var request: Request? = null
    private var startedAt = 0L
    private var result: Outcome? = null

    /**
     * The sign-in to send to Chrome: the live one if there is one (so every tab opened for it still works), else a
     * new one from [newState] and [newVerifier].
     */
    @Synchronized
    fun start(newState: () -> String = Pkce::newState, newVerifier: () -> String = Pkce::newVerifier): Request {
        val now = clock()
        request?.let { if (now - startedAt in 0 until ttlMs) return it }
        result = null
        return Request(newState(), newVerifier()).also {
            request = it
            startedAt = now
        }
    }

    @Synchronized
    fun isPending(): Boolean = request != null && clock() - startedAt in 0 until ttlMs

    /** Checks a `clahome://callback` redirect against the pending sign-in. A match (code or error) uses it up. */
    @Synchronized
    fun receive(url: String): Outcome {
        val req = request ?: return Outcome.NoPending
        val age = clock() - startedAt
        if (age !in 0 until ttlMs) {
            // Only a redirect carrying our state reports Expired; anything else stays a mismatch.
            return when (SignInPolicy.parseCallback(url, req.state)) {
                is SignInPolicy.Callback.Code, is SignInPolicy.Callback.Denied -> {
                    request = null
                    Outcome.Expired
                }
                SignInPolicy.Callback.StateMismatch -> Outcome.StateMismatch
                SignInPolicy.Callback.Invalid -> Outcome.Invalid
            }
        }
        return when (val cb = SignInPolicy.parseCallback(url, req.state)) {
            is SignInPolicy.Callback.Code -> {
                request = null
                Outcome.Code(cb.code, req.verifier)
            }
            is SignInPolicy.Callback.Denied -> {
                request = null
                Outcome.Denied(cb.error)
            }
            SignInPolicy.Callback.StateMismatch -> Outcome.StateMismatch
            SignInPolicy.Callback.Invalid -> Outcome.Invalid
        }
    }

    /** Hands a received [Outcome] to the sign-in screen (it may be recreated in between). */
    @Synchronized
    fun deliver(outcome: Outcome) {
        result = outcome
    }

    /** The delivered outcome, once. */
    @Synchronized
    fun takeResult(): Outcome? = result.also { result = null }

    @Synchronized
    fun clear() {
        request = null
        result = null
    }
}
