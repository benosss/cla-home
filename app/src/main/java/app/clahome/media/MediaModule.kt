package app.clahome.media

import app.clahome.core.AppServices
import app.clahome.core.MediaRepository
import app.clahome.core.SpotifyHandoff
import app.clahome.core.VisualizerSource
import app.clahome.media.spotify.SpotifyHandoffImpl

/** Media area factory: sessions + Bluetooth audio + palette, visualiser, Spotify handoff. */
object MediaModule {

    fun mediaRepository(graph: AppServices): MediaRepository = MediaSessionRepository(graph)

    fun visualizerSource(graph: AppServices): VisualizerSource = VisualizerSourceImpl(graph)

    fun spotifyHandoff(graph: AppServices): SpotifyHandoff = SpotifyHandoffImpl(graph)

    /** Called once per process from AppGraph.start(), off the main thread. */
    fun start(graph: AppServices) {
        (graph.media as? MediaSessionRepository)?.start()
        (graph.visualizer as? VisualizerSourceImpl)?.watch()
        (graph.spotify as? SpotifyHandoffImpl)?.start()
    }
}
