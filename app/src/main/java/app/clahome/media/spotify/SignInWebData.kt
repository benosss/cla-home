package app.clahome.media.spotify

import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage

/**
 * The sign-in WebView's leftovers: the Spotify web session cookies and DOM storage. Cleared after a sign-in
 * completes (only the encrypted OAuth tokens are kept) and on sign-out. Main thread only.
 */
internal object SignInWebData {
    fun clear() {
        try {
            CookieManager.getInstance().apply {
                removeAllCookies(null)
                flush()
            }
            WebStorage.getInstance().deleteAllData()
        } catch (e: RuntimeException) {
            // No WebView provider on this build: there is nothing to clear either.
            Log.w("SpotifyAuth", "WebView data not cleared: ${e.javaClass.simpleName}")
        }
    }
}
