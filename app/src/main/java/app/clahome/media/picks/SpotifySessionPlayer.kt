package app.clahome.media.picks

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.service.media.MediaBrowserService
import android.util.Log
import app.clahome.core.Packages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Plays a `spotify:` uri through Spotify's own media session on the unit, without any UI (round 3 safety fix: a
 * cover tap while moving must never put a full-screen activity over the Waze panel, A12 / G3).
 *
 * 1. Spotify's session is already up ([MediaSessionManager.getActiveSessions], MEDIA_CONTENT_CONTROL or the
 *    notification listener, as the media repository reads it): `transportControls.playFromUri`.
 * 2. Otherwise bind Spotify's MediaBrowserService (starts its process in the background, no UI) and use the session
 *    token it hands back. If Spotify refuses the browser connection, the bind has still started it: look for its
 *    session once more.
 *
 * Session lookups run on the caller's (io) thread; only the MediaBrowser is created on [main], which its callbacks
 * need. Nothing here waits on the main thread. Logs carry outcomes only, never the uri.
 * DEVICE-VERIFY: that Spotify accepts `playFromUri` for `spotify:track:` and `spotify:playlist:` from this app.
 */
internal class SpotifySessionPlayer(
    private val context: Context,
    private val main: CoroutineDispatcher,
    private val scope: CoroutineScope,
) {
    suspend fun play(uri: String): Boolean {
        activeController()?.let { return send(it, uri) }
        connectBrowser()?.let { token -> return send(MediaController(context, token), uri) }
        // The bind may have started Spotify even though it refused the connection: give its session a moment.
        repeat(SESSION_POLLS) {
            delay(SESSION_POLL_MS)
            activeController()?.let { return send(it, uri) }
        }
        Log.i(TAG, "No Spotify media session for a background play")
        return false
    }

    private fun activeController(): MediaController? {
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return null
        for (component in listOf(null, ComponentName(context, NOTIFICATION_LISTENER))) {
            try {
                return msm.getActiveSessions(component).firstOrNull { it.packageName == Packages.SPOTIFY }
            } catch (e: SecurityException) {
                // null needs MEDIA_CONTENT_CONTROL; the listener component needs notification access.
            }
        }
        return null
    }

    private suspend fun connectBrowser(): MediaSession.Token? {
        val service = context.packageManager
            .queryIntentServices(Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(Packages.SPOTIFY), 0)
            .firstOrNull()?.serviceInfo ?: return null
        val connected = CompletableDeferred<Boolean>()
        val browser = withContext(main) {
            MediaBrowser(
                context,
                ComponentName(service.packageName, service.name),
                object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        connected.complete(true)
                    }

                    override fun onConnectionFailed() {
                        connected.complete(false)
                    }

                    override fun onConnectionSuspended() {
                        connected.complete(false)
                    }
                },
                null,
            ).also { b -> runCatching { b.connect() }.onFailure { connected.complete(false) } }
        }
        val ok = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { connected.await() } == true
        val token = if (ok) withContext(main) { runCatching { browser.sessionToken }.getOrNull() } else null
        // Hold the connection while Spotify starts playing (playback then keeps its service alive), then let go.
        scope.launch(main) {
            delay(BROWSER_HOLD_MS)
            runCatching { browser.disconnect() }
        }
        return token
    }

    private fun send(c: MediaController, uri: String): Boolean {
        val actions = runCatching { c.playbackState?.actions }.getOrNull() ?: 0L
        val known = actions != 0L
        return runCatching {
            when {
                !known || actions and PlaybackState.ACTION_PLAY_FROM_URI != 0L -> c.transportControls.playFromUri(Uri.parse(uri), null)
                actions and PlaybackState.ACTION_PLAY_FROM_MEDIA_ID != 0L -> c.transportControls.playFromMediaId(uri, null)
                else -> return false
            }
        }.onFailure { Log.w(TAG, "Background play failed: ${it.javaClass.simpleName}") }.isSuccess
    }

    private companion object {
        const val TAG = "MusicPicks"
        const val NOTIFICATION_LISTENER = "app.clahome.system.WazeNotificationListener"
        const val CONNECT_TIMEOUT_MS = 3_000L
        const val SESSION_POLLS = 3
        const val SESSION_POLL_MS = 500L
        const val BROWSER_HOLD_MS = 30_000L
    }
}
