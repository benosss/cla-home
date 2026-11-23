package app.clahome.media.picks

import app.clahome.media.spotify.PlayContext
import app.clahome.media.spotify.PlayerState
import app.clahome.media.spotify.SpotifyTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Media page's playlist and album lists: mapping, paging, the two-column order and the scroll target. Fictional data. */
class CollectionMappingTest {

    private fun song(i: Int, title: String = "Song $i", artist: String = "Tidewater", ms: Long = 200_000L) =
        Song("spotify:track:s$i", title, artist, ms, null)

    @Test
    fun aPlaylistMapsItsSongsInOrderAndSkipsWhatCantPlay() {
        val body = """{"uri":"spotify:playlist:p1","name":"Night Drive","images":[{"url":"https://i.example.test/p-300","width":300,"height":300}],
            "tracks":{"total":5,"next":null,"items":[
              ${PicksTestData.song(0, "Coastline", "Harbour Kings")},
              {"track":{"uri":"spotify:local:x","name":"Home Recording","is_local":true}},
              null,
              {"track":null},
              ${PicksTestData.song(1, "Paper Moons", "Velvet Static")}]}}"""
        val c = CollectionMapping.playlist("spotify:playlist:p1", PicksTestData.detail(body), complete = true)
        assertEquals(listOf("Coastline", "Paper Moons"), c.songs.map { it.title })
        assertEquals(listOf("Harbour Kings", "Velvet Static"), c.songs.map { it.artist })
        assertEquals("Night Drive", c.title)
        assertEquals(SongCollection.Kind.PLAYLIST, c.kind)
        assertEquals("https://i.example.test/p-300", c.artUrl)
        assertEquals("the row art is the 64 px image", "https://i.example.test/s0-64", c.songs[0].artUrl)
        assertEquals(5, c.total)
    }

    @Test
    fun newerResponsesNameTheTrackItem() {
        val body = """{"name":"Night Drive","items":{"total":1,"items":[{"item":{"uri":"spotify:track:t9","name":"Low Tide","duration_ms":284000,"artists":[{"name":"Tidewater"}]}}]}}"""
        val c = CollectionMapping.playlist("spotify:playlist:p1", PicksTestData.detail(body), complete = true)
        assertEquals(listOf("Low Tide"), c.songs.map { it.title })
        assertEquals(284_000L, c.durationMs)
    }

    @Test
    fun laterPagesAppendAndTheMetaLineReadsLikeTheMockUp() {
        val detail = PicksTestData.detail(PicksTestData.playlistDetail(total = 4, first = 2))
        val more = CollectionMapping.songsOf(PicksTestData.trackPage(PicksTestData.page(2, 4, 4, next = false)))
        val c = CollectionMapping.playlist("spotify:playlist:p1", detail, more, complete = true)
        assertEquals(listOf("spotify:track:s0", "spotify:track:s1", "spotify:track:s2", "spotify:track:s3"), c.songs.map { it.uri })
        assertEquals("Tidewater · 4 songs · 13 min", CollectionMapping.meta(c))
        assertEquals("no length until every page is in", "Tidewater · 4 songs", CollectionMapping.meta(c.copy(complete = false)))
    }

    @Test
    fun theArtistLineNamesTheTwoMostFrequent() {
        val songs = listOf(
            song(0, artist = "Harbour Kings"), song(1, artist = "Velvet Static"), song(2, artist = "Tidewater"),
            song(3, artist = "Tidewater"), song(4, artist = "Velvet Static"), song(5, artist = "Velvet Static, Tidewater"),
        )
        assertEquals("Velvet Static, Tidewater and more", CollectionMapping.artistSummary(songs))
        assertEquals("Tidewater", CollectionMapping.artistSummary(listOf(song(0), song(1))))
        assertEquals("", CollectionMapping.artistSummary(emptyList()))
    }

    @Test
    fun lengthsAndDurations() {
        assertEquals("2 h 51 min", CollectionMapping.length((2 * 3600 + 51 * 60) * 1000L))
        assertEquals("42 min", CollectionMapping.length(42 * 60_000L))
        assertEquals("1 h", CollectionMapping.length(3_600_000L))
        assertEquals("3:18", CollectionMapping.duration(198_000L))
        assertEquals("0:05", CollectionMapping.duration(5_400L))
    }

    @Test
    fun anAlbumUsesItsOwnArtForEveryRow() {
        val c = CollectionMapping.album("spotify:album:a1", PicksTestData.album(), complete = true)
        assertEquals(SongCollection.Kind.ALBUM, c.kind)
        assertEquals("Low Tide Radio", c.title)
        assertEquals("Tidewater", c.artists)
        assertEquals(listOf("https://i.example.test/a1-64", "https://i.example.test/a1-64"), c.songs.map { it.artUrl })
        assertEquals("Tidewater · 2 songs · 9 min", CollectionMapping.meta(c))
    }

    @Test
    fun onlyPlaylistAndAlbumUrisOpen() {
        assertEquals(SongCollection.Kind.PLAYLIST to "p1", CollectionMapping.parse("spotify:playlist:p1"))
        assertEquals(SongCollection.Kind.ALBUM to "a1", CollectionMapping.parse("spotify:album:a1"))
        assertNull(CollectionMapping.parse("spotify:artist:r1"))
        assertNull(CollectionMapping.parse("spotify:playlist:"))
        assertNull("nothing that could change the request path", CollectionMapping.parse("spotify:playlist:../me"))
        assertNull(CollectionMapping.parse(null))
    }

    @Test
    fun thePlayingContextIsKeptOnlyForAPlaylistOrAlbum() {
        val p = CollectionMapping.playing(PicksTestData.player())!!
        assertEquals(PlayingContext("spotify:playlist:p1", "spotify:track:s2", "Ocean Static"), p)
        val artist = PlayerState(context = PlayContext("spotify:artist:r1", "artist"), item = SpotifyTrack(uri = "spotify:track:s2", name = "Ocean Static"))
        assertEquals(PlayingContext(null, "spotify:track:s2", "Ocean Static"), CollectionMapping.playing(artist))
        assertNull(CollectionMapping.playing(null))
    }

    // ---- The two columns ----

    @Test
    fun songsRunDownTheLeftColumnThenTheRightInBlocksOfFive() {
        // 1-5 left, 6-10 right, then 11-15 left and 16-20 right below them.
        assertEquals(listOf(0, 1, 2, 3, 4), (0 until 5).map { CollectionMapping.songAt(it, 0, 20) })
        assertEquals(listOf(5, 6, 7, 8, 9), (0 until 5).map { CollectionMapping.songAt(it, 1, 20) })
        assertEquals(listOf(10, 15), listOf(CollectionMapping.songAt(5, 0, 20), CollectionMapping.songAt(5, 1, 20)))
        assertEquals(listOf(0, 5, 1, 6, 2, 7, 3, 8, 4, 9), CollectionMapping.columnMajor(10))
        assertEquals(10, CollectionMapping.rowCount(20))
        // 48 songs (the mock-up): the last block has 8, so its right column holds 3.
        assertEquals(25, CollectionMapping.rowCount(48))
        assertEquals(listOf(45, 46, 47, -1, -1), (20 until 25).map { CollectionMapping.songAt(it, 1, 48) })
        assertEquals(listOf(40, 41, 42, 43, 44), (20 until 25).map { CollectionMapping.songAt(it, 0, 48) })
        assertEquals(3, CollectionMapping.rowCount(3))
        assertEquals(-1, CollectionMapping.songAt(0, 1, 3))
        assertEquals(0, CollectionMapping.rowCount(0))
    }

    @Test
    fun everySongSitsInTheRowItIsDrawnIn() {
        for (count in listOf(1, 7, 10, 23, 48)) {
            val seen = mutableListOf<Int>()
            for (row in 0 until CollectionMapping.rowCount(count)) for (col in 0..1) {
                val i = CollectionMapping.songAt(row, col, count)
                if (i >= 0) {
                    assertEquals(row, CollectionMapping.rowOf(i))
                    seen += i
                }
            }
            assertEquals((0 until count).toList(), seen.sorted())
        }
    }

    @Test
    fun theScrollTargetIsThePlayingSongWithARowAbove() {
        val songs = List(30) { song(it) } + song(30, "Slow Burn", "Amber Fields") + song(31, "Slow Burn", "Quiet Pier")
        assertEquals("by uri", 12, CollectionMapping.targetIndex(songs, "spotify:track:s12", "Something else", null))
        assertEquals("by the title the car shows", 30, CollectionMapping.targetIndex(songs, null, "slow burn", null))
        assertEquals("the artist settles a shared title", 31, CollectionMapping.targetIndex(songs, "spotify:track:gone", "Slow Burn", "Quiet Pier"))
        assertEquals(-1, CollectionMapping.targetIndex(songs, null, "Not Here", "Tidewater"))
        assertEquals(-1, CollectionMapping.targetIndex(songs, null, null, null))
        // Song 31 (index 30) is in block 3 (songs 30-39), left column, row 15: the list opens a row above it.
        assertEquals(15, CollectionMapping.rowOf(30))
        assertEquals(14, CollectionMapping.scrollRow(30))
        assertEquals("song 8 (right column, third row) is on the first screen: the top", 0, CollectionMapping.scrollRow(7))
        assertEquals("song 5 (the fifth row) needs one row of scrolling", 3, CollectionMapping.scrollRow(4))
        assertEquals(0, CollectionMapping.scrollRow(0))
        assertEquals("not in the list: the top", 0, CollectionMapping.scrollRow(-1))
    }

    @Test
    fun theFirstPageMayBeAllThereIs() {
        val c = CollectionMapping.playlist("spotify:playlist:p1", PicksTestData.detail(PicksTestData.playlistDetail(total = 3)), complete = true)
        assertEquals(3, c.songs.size)
        assertTrue(c.complete)
    }
}
