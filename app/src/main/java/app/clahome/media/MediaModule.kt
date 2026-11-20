@file:Suppress("UNUSED_PARAMETER") // Stub factories ignore the graph; remove with the stubs.

package app.clahome.media

import android.content.Context
import android.content.Intent
import app.clahome.BuildConfig
import app.clahome.core.AppServices
import app.clahome.core.HandoffReason
import app.clahome.core.HandoffStatus
import app.clahome.core.MediaRepository
import app.clahome.core.MediaState
import app.clahome.core.SpotifyHandoff
import app.clahome.core.VisualizerMode
import app.clahome.core.VisualizerSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Media area factory (owner: media builder). Replace the stub internals with real implementations;
 * keep the function signatures, they are what AppGraph calls.
 */
object MediaModule {

    fun mediaRepository(graph: AppServices): MediaRepository = StubMediaRepository()

    fun visualizerSource(graph: AppServices): VisualizerSource = StubVisualizerSource()

    fun spotifyHandoff(graph: AppServices): SpotifyHandoff = StubSpotifyHandoff()

    /** Called once per process from AppGraph.start(), off the main thread. Start long-lived work here. */
    fun start(graph: AppServices) {}
}

private class StubMediaRepository : MediaRepository {
    override val state: StateFlow<MediaState?> = MutableStateFlow(null)
    override fun next() {}
    override fun previous() {}
    override fun playPause() {}
    override fun seekTo(positionMs: Long) {}
    override fun openApp(packageName: String) {}
}

private class StubVisualizerSource : VisualizerSource {
    override val levels: StateFlow<FloatArray> = MutableStateFlow(FloatArray(VisualizerSource.BANDS))
    override val mode: StateFlow<VisualizerMode> = MutableStateFlow(VisualizerMode.OFF)
    override fun start() {}
    override fun stop() {}
}

private class StubSpotifyHandoff : SpotifyHandoff {
    override val isConfigured: Boolean = BuildConfig.SPOTIFY_CLIENT_ID.isNotEmpty()
    override val status: StateFlow<HandoffStatus> =
        MutableStateFlow(if (isConfigured) HandoffStatus.SignedOut else HandoffStatus.NotConfigured)
    override val isSignedIn: StateFlow<Boolean> = MutableStateFlow(false)
    override fun trigger(reason: HandoffReason) {}
    override fun signInIntent(context: Context): Intent = Intent(context, SpotifyAuthActivity::class.java)
    override fun signOut() {}
}
