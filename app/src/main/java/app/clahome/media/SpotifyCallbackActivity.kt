package app.clahome.media

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import app.clahome.media.spotify.BrowserSignIn
import app.clahome.media.spotify.PendingBrowserSignIn
import app.clahome.media.spotify.PendingBrowserSignIn.Outcome

/**
 * UNTRUSTED INPUT. Receives Chrome's `clahome://callback` redirect after a browser sign-in ([BrowserSignIn]). It is
 * exported (the browser must reach it), so any app can send it anything: the redirect counts only if its `state`
 * matches the one pending sign-in, within 10 minutes, once ([PendingBrowserSignIn]). Anything else is dropped
 * without opening a screen.
 *
 * No UI of its own: a match is handed to [SpotifyAuthActivity] in memory (never in an intent, so the code isn't
 * written to another intent or the activity log again), which exchanges it and comes to the front over Chrome. Logs
 * carry the outcome's kind only, never the URL, code, state or verifier.
 */
class SpotifyCallbackActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handle(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
        finish()
    }

    private fun handle(intent: Intent?) {
        val outcome = outcomeOf(intent, BrowserSignIn.pending)
        Log.i(TAG, "Browser sign-in redirect: ${kind(outcome)}")
        if (!opensSignIn(outcome)) return
        BrowserSignIn.pending.deliver(outcome)
        try {
            startActivity(SpotifyAuthActivity.browserResultIntent(this))
        } catch (e: RuntimeException) {
            Log.w(TAG, "Sign-in screen not opened: ${e.javaClass.simpleName}")
        }
    }

    internal companion object {
        const val TAG = "SpotifyAuth"

        /** Only a VIEW of `clahome://callback` is read; everything else is [Outcome.Invalid]. */
        fun outcomeOf(intent: Intent?, pending: PendingBrowserSignIn): Outcome {
            if (intent?.action != Intent.ACTION_VIEW) return Outcome.Invalid
            val url = intent.dataString ?: return Outcome.Invalid
            if (url.length > MAX_URL_LENGTH) return Outcome.Invalid
            return pending.receive(url)
        }

        /** The sign-in screen opens only for the pending sign-in's own redirect (a code, an error, or too late). */
        fun opensSignIn(outcome: Outcome): Boolean =
            outcome is Outcome.Code || outcome is Outcome.Denied || outcome == Outcome.Expired

        fun kind(outcome: Outcome): String = when (outcome) {
            is Outcome.Code -> "code"
            is Outcome.Denied -> "denied"
            Outcome.Expired -> "expired"
            Outcome.NoPending -> "no pending sign-in"
            Outcome.StateMismatch -> "state mismatch"
            Outcome.Invalid -> "invalid"
        }

        private const val MAX_URL_LENGTH = 4_096
    }
}
