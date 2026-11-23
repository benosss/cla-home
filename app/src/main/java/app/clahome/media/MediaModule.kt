package app.clahome.media

import app.clahome.core.AppServices
import app.clahome.core.MediaRepository
import app.clahome.core.SpotifyHandoff
import app.clahome.core.VisualizerSource
import app.clahome.media.picks.CoverLoader
import app.clahome.media.picks.CoverSource
import app.clahome.media.picks.MusicPicks
import app.clahome.media.picks.MusicPicksImpl
import app.clahome.media.spotify.OkHttpSpotifyApi
import app.clahome.media.spotify.SpotifyHandoffImpl
import java.io.File
import java.util.WeakHashMap

/** Media area factory: sessions + Bluetooth audio + palette, visualiser, Spotify handoff, the music card's picks. */
object MediaModule {

    fun mediaRepository(graph: AppServices): MediaRepository = MediaSessionRepository(graph)

    fun visualizerSource(graph: AppServices): VisualizerSource = VisualizerSourceImpl(graph)

    fun spotifyHandoff(graph: AppServices): SpotifyHandoff = SpotifyHandoffImpl(graph)

    private val picks = WeakHashMap<AppServices, MusicPicks>()
    private val covers = WeakHashMap<AppServices, CoverSource>()

    /**
     * The one cover cache per graph: the picks' covers, Up next art shared as a CDN URL and the playing track's CDN
     * art (when the app gives no bitmap) all load through it. Cheap: no client or file is touched until a load.
     */
    internal fun covers(graph: AppServices): CoverSource = synchronized(covers) {
        covers.getOrPut(graph) {
            val env = graph.env
            CoverLoader(
                httpClient = { OkHttpSpotifyApi.sharedClient },
                dir = { File(env.context.cacheDir, CoverLoader.DIR_NAME) },
                io = env.dispatchers.io,
                scope = env.scope,
            )
        }
    }

    /**
     * The music card's Up next / Recent / Playlists lists and actions: one instance per graph (the same one
     * [start] starts), so the integrator can expose it with `val musicPicks by lazy { MediaModule.musicPicks(this) }`.
     * Cheap: nothing is read until [start].
     */
    fun musicPicks(graph: AppServices): MusicPicks = synchronized(picks) {
        picks.getOrPut(graph) { MusicPicksImpl.create(graph) }
    }

    /** Called once per process from AppGraph.start(), off the main thread. */
    fun start(graph: AppServices) {
        (graph.media as? MediaSessionRepository)?.start()
        (graph.visualizer as? VisualizerSourceImpl)?.watch()
        (graph.spotify as? SpotifyHandoffImpl)?.start()
        (musicPicks(graph) as? MusicPicksImpl)?.start()
    }
}
