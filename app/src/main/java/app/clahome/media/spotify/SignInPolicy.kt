package app.clahome.media.spotify

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

/**
 * What the Spotify sign-in WebView may do (REQUIREMENTS D4/I2, SPEC section 8), as pure functions so the rules
 * are unit-tested:
 *
 * - Top-level pages load only over HTTPS from Spotify's account hosts ([ACCOUNT_HOSTS]): the login/consent
 *   pages and the login challenge (captcha) page. JavaScript therefore only ever runs for those origins (plus
 *   the frames they embed themselves, e.g. reCAPTCHA).
 * - Main-frame requests are checked again where every request passes ([request]): a form POST doesn't go through
 *   `shouldOverrideUrlLoading`, so without this a main-frame POST to another host would load and run its script.
 * - Frames must be HTTPS from the login's own hosts or its captcha vendors ([FRAME_HOST_SUFFIXES]; DEVICE-VERIFY with
 *   the real login, K5), or `about:`/inline documents. Sub-resources must be HTTPS or inline (`data:`/`blob:`, which
 *   reach neither the network nor the device). `file:`, `content:`, `javascript:`, `intent:` and plain HTTP are
 *   refused everywhere.
 * - `clahome://callback` is consumed by us and never loaded.
 */
object SignInPolicy {
    val ACCOUNT_HOSTS = setOf("accounts.spotify.com", "challenge.spotify.com")

    /** Frames the login may embed: Spotify itself and the captcha vendors it uses. Matched as host suffixes. */
    val FRAME_HOST_SUFFIXES = setOf(
        "spotify.com",
        "scdn.co",
        "spotifycdn.com",
        "google.com",
        "gstatic.com",
        "recaptcha.net",
        "hcaptcha.com",
        "arkoselabs.com",
    )

    /** Oldest WebView (Chromium) major version the sign-in runs on; older renderers have known exploitable bugs. */
    const val MIN_WEBVIEW_MAJOR = 80
    private const val CALLBACK_SCHEME = "clahome"
    private const val CALLBACK_HOST = "callback"

    enum class Decision { ALLOW, BLOCK, CALLBACK }

    /** A navigation of the main frame ([mainFrame]) or of a sub-frame. */
    fun navigation(url: String, mainFrame: Boolean): Decision {
        // Embedded frames (e.g. the captcha) start as about:blank or inline documents; that's harmless.
        if (!mainFrame && url.trim().substringBefore(':', "").lowercase() in INLINE_FRAME_SCHEMES) return Decision.ALLOW
        val uri = parse(url) ?: return Decision.BLOCK
        val scheme = uri.scheme?.lowercase()
        if (scheme == CALLBACK_SCHEME) {
            return if (mainFrame && uri.host?.lowercase() == CALLBACK_HOST) Decision.CALLBACK else Decision.BLOCK
        }
        if (scheme != "https" || uri.rawUserInfo != null) return Decision.BLOCK
        if (!mainFrame) return if (isFrameHost(uri.host)) Decision.ALLOW else Decision.BLOCK
        return if (isAccountHost(uri.host)) Decision.ALLOW else Decision.BLOCK
    }

    /**
     * Every request, from `shouldInterceptRequest`: sub-resources by [subresourceAllowed], main-frame documents (form
     * POSTs included) only from the account hosts.
     */
    fun request(url: String, mainFrame: Boolean): Boolean {
        if (!subresourceAllowed(url)) return false
        if (!mainFrame) return true
        return isAccountHost(parse(url)?.host)
    }

    fun isFrameHost(host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return FRAME_HOST_SUFFIXES.any { h == it || h.endsWith(".$it") }
    }

    /** True if a WebView with [versionName] (e.g. "119.0.6045.193") is new enough; unknown versions pass. */
    fun webViewSupported(versionName: String?): Boolean {
        val major = versionName?.substringBefore('.')?.toIntOrNull() ?: return true
        return major >= MIN_WEBVIEW_MAJOR
    }

    /** Any request the page makes (scripts, images, XHR, frames): HTTPS, or inline `data:`/`blob:` content. */
    fun subresourceAllowed(url: String): Boolean {
        val scheme = url.trim().substringBefore(':', missingDelimiterValue = "").lowercase()
        if (scheme == "data" || scheme == "blob") return true
        val uri = parse(url) ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && uri.rawUserInfo == null
    }

    fun isAccountHost(host: String?): Boolean = host != null && host.lowercase().trimEnd('.') in ACCOUNT_HOSTS

    sealed interface Callback {
        data class Code(val code: String) : Callback

        /** The user cancelled on Spotify's consent page (`error=access_denied`) or Spotify reported an error. */
        data class Denied(val error: String) : Callback

        /** The `state` didn't match this sign-in: possibly forged. Nothing is exchanged. */
        data object StateMismatch : Callback
        data object Invalid : Callback
    }

    /** Reads `clahome://callback?code=...&state=...` (or `?error=...&state=...`). */
    fun parseCallback(url: String, expectedState: String): Callback {
        val uri = parse(url) ?: return Callback.Invalid
        if (!uri.scheme.equals(CALLBACK_SCHEME, ignoreCase = true) || !uri.host.equals(CALLBACK_HOST, ignoreCase = true)) {
            return Callback.Invalid
        }
        val params = query(uri.rawQuery)
        if (params["state"] != expectedState || expectedState.isEmpty()) return Callback.StateMismatch
        params["error"]?.let { return Callback.Denied(it.take(MAX_ERROR_LENGTH)) }
        val code = params["code"]?.takeIf { it.isNotEmpty() && it.length <= MAX_CODE_LENGTH } ?: return Callback.Invalid
        return Callback.Code(code)
    }

    private fun parse(url: String): URI? = try {
        URI(url.trim())
    } catch (e: URISyntaxException) {
        null
    }

    private fun query(raw: String?): Map<String, String> {
        if (raw.isNullOrEmpty()) return emptyMap()
        return raw.split('&').mapNotNull { pair ->
            val i = pair.indexOf('=')
            if (i <= 0) return@mapNotNull null
            try {
                URLDecoder.decode(pair.substring(0, i), "UTF-8") to URLDecoder.decode(pair.substring(i + 1), "UTF-8")
            } catch (e: IllegalArgumentException) {
                null
            }
        }.toMap()
    }

    private val INLINE_FRAME_SCHEMES = setOf("about", "data", "blob")
    private const val MAX_CODE_LENGTH = 2_048
    private const val MAX_ERROR_LENGTH = 64
}
