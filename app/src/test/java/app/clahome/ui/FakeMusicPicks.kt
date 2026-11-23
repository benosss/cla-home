package app.clahome.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.clahome.media.picks.CollectionState
import app.clahome.media.picks.MusicPicks
import app.clahome.media.picks.Pick
import app.clahome.media.picks.PickList
import app.clahome.media.picks.PickTab
import app.clahome.media.picks.PlayingContext
import app.clahome.media.picks.Song
import app.clahome.media.picks.SongCollection
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The music card's lists for tests and goldens, with the round 3 spec's fictional data (section 9; the covers as in
 * the design doc's "Final Home" mock). Every list starts Ready; tests set other states through [lists]. Covers are
 * drawn here (a diagonal gradient with a simple shape) at the size the card asks for, and every call is recorded.
 */
internal class FakeMusicPicks : MusicPicks {
    val lists: Map<PickTab, MutableStateFlow<PickList>> = mapOf(
        PickTab.UP_NEXT to MutableStateFlow(PickList.Ready(UP_NEXT)),
        PickTab.RECENT to MutableStateFlow(PickList.Ready(RECENT)),
        PickTab.PLAYLISTS to MutableStateFlow(PickList.Ready(PLAYLISTS)),
    )
    val played = mutableListOf<Pick>()
    val refreshed = mutableListOf<PickTab>()
    var signIns = 0

    /** The sizes the card asked covers at, by url. */
    val coverSizes = mutableMapOf<String, Int>()

    override fun list(tab: PickTab) = lists.getValue(tab)

    override fun play(pick: Pick) {
        played += pick
    }

    override fun refresh(tab: PickTab) {
        refreshed += tab
    }

    override fun signIn() {
        signIns++
    }

    /** The opened playlists: Drive Home is ready (the mock-up's songs); anything else stays loading unless a test sets it. */
    val collections = mutableMapOf<String, MutableStateFlow<CollectionState>>()

    /** Every playInContext: (context, song or null, shuffle). */
    val contextPlays = mutableListOf<Triple<String, String?, Boolean?>>()
    val playingContext = MutableStateFlow<PlayingContext?>(null)
    var playingRefreshes = 0

    override fun collection(uri: String) = collections.getOrPut(uri) {
        MutableStateFlow(if (uri == DRIVE_HOME.uri) CollectionState.Ready(DRIVE_HOME) else CollectionState.Loading)
    }

    override fun playInContext(contextUri: String, trackUri: String?, shuffle: Boolean?) {
        contextPlays += Triple(contextUri, trackUri, shuffle)
    }

    override val playing get() = playingContext

    override fun refreshPlaying() {
        playingRefreshes++
    }

    override suspend fun cover(url: String, sizePx: Int): ImageBitmap? {
        coverSizes[url] = sizePx
        val art = artFor(url) ?: return null
        return drawCover(art, sizePx)
    }

    private class Art(val a: Int, val b: Int, val shape: Int, val mosaic: List<Pair<Int, Int>>? = null)

    companion object {
        private fun track(id: String, title: String, artist: String) =
            Pick("spotify:track:$id", title, artist, "fake://$id", Pick.Kind.TRACK)

        private fun queued(id: Long, title: String, artist: String) =
            Pick("queue:$id", title, artist, "fake://q$id", Pick.Kind.QUEUE_ITEM, queueId = id)

        private fun playlist(id: String, title: String, songs: Int) =
            Pick("spotify:playlist:$id", title, "$songs songs", "fake://$id", Pick.Kind.PLAYLIST)

        val UP_NEXT = listOf(
            queued(21, "Night Drive", "Lumen Coast"),
            queued(22, "Coastline", "Harbour Kids"),
            queued(23, "Slow Burn", "Amber Fields"),
            queued(24, "Paper Moons", "Velvet Static"),
        )

        val RECENT = listOf(
            track("glasshouse", "Glass House", "Neon Orchard"),
            track("lowsun", "Low Sun", "Northbound"),
            track("tinroof", "Tin Roof", "Quiet Engines"),
            track("afterdark", "After Dark", "Silver Arcade"),
            track("wildfire", "Wildfire", "Pale Harbour"),
            track("undertow", "Undertow", "Lumen Coast"),
        )

        val PLAYLISTS = listOf(
            playlist("drivehome", "Drive Home", 38),
            playlist("sundayslow", "Sunday Slow", 21),
            playlist("roadmix", "Road Mix", 64),
            playlist("focushour", "Focus Hour", 15),
        )

        /** The mock-up's playlist songs (docs/mocks/media-v4/a.html), then more of the same fictional bands. */
        private val SONGS = listOf(
            "Coastline" to "Harbour Kings", "Paper Moons" to "Velvet Static", "Slow Burn" to "Amber Fields",
            "Harbour Lights" to "Tidewater", "Northbound" to "Tidewater", "Salt Air" to "Coastline Club",
            "Low Tide" to "Tidewater", "Night Bus" to "Lumen Collective", "Glass Coast" to "Velvet Static",
            "Last Ferry" to "Harbour Kings", "Pier Lights" to "Velvet Static", "Long Road" to "Amber Fields",
            "Sea Glass" to "Tidewater", "Midnight Run" to "Lumen Collective", "Copper Sky" to "Velvet Static",
        )
        private val LENGTHS = listOf(222, 245, 198, 301, 236, 207, 284, 189, 252, 231, 214, 268, 193, 247, 226)

        fun song(i: Int): Song {
            val (title, artist) = SONGS[i % SONGS.size]
            val name = if (i < SONGS.size) title else "$title ${i / SONGS.size + 1}"
            return Song("spotify:track:s$i", name, artist, LENGTHS[i % LENGTHS.size] * 1000L, "fake://song${i % SONGS.size}")
        }

        /** Drive Home (the Playlists chip's first cover), 38 songs: Slow Burn is the third. */
        val DRIVE_HOME = SongCollection(
            uri = "spotify:playlist:drivehome",
            kind = SongCollection.Kind.PLAYLIST,
            title = "Drive Home",
            artUrl = "fake://drivehome",
            artists = "Velvet Static, Tidewater and more",
            total = 38,
            songs = List(38) { song(it) },
            complete = true,
        )

        /** Titles that test the wrap rule: words over two lines, an ellipsized rest, and one word too long to fit. */
        val LONG_TITLES = listOf(
            track("harbourlights", "Somewhere Between the Harbour Lights", "Lumen Coast"),
            track("kaleido", "Kaleidoscopically", "Velvet Static"),
            track("tide", "Tide", "Harbour Kids"),
            track("wavesbreak", "When the Waves Break Over Northbound Piers", "Amber Fields with a Very Long Name"),
        )

        private val ART: Map<String, Art> = mapOf(
            "fake://q21" to Art(0xFF7C3AED.toInt(), 0xFFEC4899.toInt(), 0),
            "fake://q22" to Art(0xFF0EA5E9.toInt(), 0xFF1E3A8A.toInt(), 2),
            "fake://q23" to Art(0xFFF59E0B.toInt(), 0xFFB91C1C.toInt(), 3),
            "fake://q24" to Art(0xFF10B981.toInt(), 0xFF064E3B.toInt(), 1),
            "fake://glasshouse" to Art(0xFFF472B6.toInt(), 0xFF6D28D9.toInt(), 2),
            "fake://lowsun" to Art(0xFFFB923C.toInt(), 0xFF7C2D12.toInt(), 0),
            "fake://tinroof" to Art(0xFF64748B.toInt(), 0xFF0F172A.toInt(), 3),
            "fake://afterdark" to Art(0xFF22D3EE.toInt(), 0xFF4338CA.toInt(), 1),
            "fake://wildfire" to Art(0xFFA3E635.toInt(), 0xFF166534.toInt(), 0),
            "fake://undertow" to Art(0xFF7C3AED.toInt(), 0xFFEC4899.toInt(), 2),
            "fake://drivehome" to Art(0, 0, 0, listOf(0xFF7C3AED to 0xFFEC4899, 0xFF0EA5E9 to 0xFF1E3A8A, 0xFFF59E0B to 0xFFB91C1C, 0xFF10B981 to 0xFF064E3B).ints()),
            "fake://sundayslow" to Art(0, 0, 0, listOf(0xFFFB923C to 0xFF7C2D12, 0xFFF472B6 to 0xFF6D28D9, 0xFF64748B to 0xFF0F172A, 0xFF22D3EE to 0xFF4338CA).ints()),
            "fake://roadmix" to Art(0xFFEF4444.toInt(), 0xFF1F2937.toInt(), 3),
            "fake://focushour" to Art(0, 0, 0, listOf(0xFFA3E635 to 0xFF166534, 0xFFE879F9 to 0xFF831843, 0xFF0EA5E9 to 0xFF14B8A6, 0xFFF59E0B to 0xFF7C2D12).ints()),
            "fake://harbourlights" to Art(0xFF0EA5E9.toInt(), 0xFF1E3A8A.toInt(), 2),
            "fake://kaleido" to Art(0xFFE879F9.toInt(), 0xFF831843.toInt(), 1),
            "fake://tide" to Art(0xFF22D3EE.toInt(), 0xFF4338CA.toInt(), 0),
            "fake://wavesbreak" to Art(0xFFF59E0B.toInt(), 0xFF7C2D12.toInt(), 3),
        )

        private val SONG_ART = listOf(
            0xFF7B3FE4 to 0xFFE0459B, 0xFF0EA5E9 to 0xFF1E3A8A, 0xFFF59E3A to 0xFFC2410C, 0xFF10B981 to 0xFF065F46,
            0xFFF43F5E to 0xFF7C2D12, 0xFFA855F7 to 0xFF312E81, 0xFF14B8A6 to 0xFF134E4A, 0xFFEAB308 to 0xFF78350F,
            0xFF3B82F6 to 0xFF1E1B4B, 0xFFEC4899 to 0xFF831843,
        )

        private fun artFor(url: String): Art? = ART[url] ?: url.removePrefix("fake://song").toIntOrNull()?.let { i ->
            val (a, b) = SONG_ART[i % SONG_ART.size]
            Art(a.toInt(), b.toInt(), -1)
        }

        private fun List<Pair<Long, Long>>.ints() = map { it.first.toInt() to it.second.toInt() }

        private fun gradient(a: Int, b: Int, x: Float, y: Float, w: Float) =
            Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(x, y, x + w, y + w, a, b, Shader.TileMode.CLAMP) }

        private fun drawCover(art: Art, size: Int): ImageBitmap {
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val s = size.toFloat()
            val mosaic = art.mosaic
            if (mosaic != null) {
                val h = s / 2
                mosaic.forEachIndexed { i, (a, b) ->
                    val x = (i % 2) * h
                    val y = (i / 2) * h
                    c.drawRect(x, y, x + h, y + h, gradient(a, b, x, y, h))
                }
                return bmp.asImageBitmap()
            }
            c.drawRect(0f, 0f, s, s, gradient(art.a, art.b, 0f, 0f, s))
            val u = s / 100f
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            when (art.shape) {
                0 -> c.drawCircle(64 * u, 38 * u, 20 * u, p.apply { color = 0x80FFFFFF.toInt() })
                1 -> {
                    p.color = 0x4DFFFFFF
                    p.strokeWidth = 7 * u
                    c.drawLine(-10 * u, 70 * u, 70 * u, -10 * u, p)
                    c.drawLine(10 * u, 90 * u, 90 * u, 10 * u, p)
                    c.drawLine(30 * u, 110 * u, 110 * u, 30 * u, p)
                }
                2 -> c.drawPath(
                    Path().apply {
                        moveTo(0f, 66 * u); quadTo(25 * u, 48 * u, 50 * u, 66 * u); quadTo(75 * u, 84 * u, 100 * u, 66 * u)
                        lineTo(100 * u, 100 * u); lineTo(0f, 100 * u); close()
                    },
                    p.apply { color = 0x52000000 },
                )
                -1 -> Unit // a plain gradient (the mock-up's song art)
                else -> c.drawPath(
                    Path().apply { moveTo(18 * u, 86 * u); lineTo(50 * u, 24 * u); lineTo(82 * u, 86 * u); close() },
                    p.apply { color = 0x47FFFFFF },
                )
            }
            return bmp.asImageBitmap()
        }
    }
}
