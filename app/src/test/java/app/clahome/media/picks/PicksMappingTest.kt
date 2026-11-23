package app.clahome.media.picks

import app.clahome.core.QueueItem
import app.clahome.media.picks.PicksTestData.json
import app.clahome.media.picks.PicksTestData.playlist
import app.clahome.media.picks.PicksTestData.playlistsBody
import app.clahome.media.picks.PicksTestData.recentBody
import app.clahome.media.picks.PicksTestData.track
import app.clahome.media.spotify.PlaylistsResponse
import app.clahome.media.spotify.RecentlyPlayedResponse
import app.clahome.media.spotify.SpotifyImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Web API JSON and the session queue as covers (Robolectric only for the queue art bitmap): parsing, de-duplication, order, limits, images. */
@RunWith(RobolectricTestRunner::class)
class PicksMappingTest {

    private fun recent(body: String) = PicksMapping.recent(json.decodeFromString(RecentlyPlayedResponse.serializer(), body))

    private fun playlists(body: String) = PicksMapping.playlists(json.decodeFromString(PlaylistsResponse.serializer(), body))

    @Test
    fun recentIsNewestFirstWithOneCoverPerTrack() {
        val picks = PicksMapping.recent(PicksTestData.recent())
        assertEquals(listOf("Ocean Static", "Night Drive", "Coastline", "Slow Burn", "Paper Moons"), picks.map { it.title })
        val first = picks.first()
        assertEquals("spotify:track:t1", first.key)
        assertEquals("Tidewater", first.subtitle)
        assertEquals(Pick.Kind.TRACK, first.kind)
        assertNull(first.queueId)
        assertEquals("the 300 px image covers a 136 px cover", "https://i.example.test/t1-300", first.artUrl)
    }

    @Test
    fun recentSortsByPlayedAtAndTheNewestPlayOfATrackWins() {
        val picks = recent(
            recentBody(
                track("old", "Coastline", "Quiet Pier", "2026-11-20T10:00:00Z"),
                track("a", "Night Drive", "Tidewater", "2026-11-20T12:00:00.000Z"),
                track("old", "Coastline", "Quiet Pier", "2026-11-20T13:00:00Z"),
            ),
        )
        assertEquals(listOf("Coastline", "Night Drive"), picks.map { it.title })
    }

    @Test
    fun recentKeepsTwelveAndSkipsWhatTheCarCantPlay() {
        val many = (1..30).map { track("id$it", "Song $it", "Tidewater", "2026-11-20T10:%02d:00Z".format(59 - it)) }
        assertEquals(PicksMapping.KEEP, recent(recentBody(*many.toTypedArray())).size)
        val odd = recentBody(
            """{"track":{"id":null,"uri":"spotify:local:Tidewater::Paper+Moons:200","name":"Paper Moons","is_local":true},"played_at":"2026-11-20T10:00:00Z"}""",
            """{"track":null,"played_at":"2026-11-20T10:00:00Z"}""",
            "null",
            """{"track":{"id":"x","uri":"spotify:track:x","name":"  ","artists":[]},"played_at":"2026-11-20T10:00:00Z"}""",
            """{"track":{"id":"y","uri":"spotify:track:y","name":"Slow Burn","artists":[{"name":"Tidewater"},{"name":"Quiet Pier"}],"album":null},"played_at":"bad date"}""",
        )
        val picks = recent(odd)
        assertEquals(1, picks.size)
        assertEquals("Tidewater, Quiet Pier", picks.single().subtitle)
        assertNull(picks.single().artUrl)
    }

    @Test
    fun playlistsKeepSpotifysOrderWithASongCount() {
        val picks = PicksMapping.playlists(PicksTestData.playlists())
        assertEquals(listOf("Drive Home", "Sunday Slow", "Road Mix", "Focus Hour"), picks.map { it.title })
        assertEquals(listOf("38 songs", "21 songs", "64 songs", "15 songs"), picks.map { it.subtitle })
        assertEquals("spotify:playlist:p1", picks.first().key)
        assertEquals(Pick.Kind.PLAYLIST, picks.first().kind)
        assertEquals("a mosaic without sizes is still used", "https://mosaic.example.test/p1", picks.first().artUrl)
    }

    @Test
    fun playlistsSurviveNullEntriesMissingFieldsAndTheNewItemsName() {
        val picks = playlists(
            playlistsBody(
                "null",
                playlist("p1", "Drive Home", 1),
                """{"id":"p2","name":"Road Mix","images":null,"items":{"total":64}}""",
                playlist("p3", "", 5),
                playlist("p1", "Drive Home", 1),
                playlist("p4", "Focus Hour", null),
            ),
        )
        assertEquals(listOf("Drive Home", "Road Mix", "Focus Hour"), picks.map { it.title })
        assertEquals(listOf("1 song", "64 songs", ""), picks.map { it.subtitle })
        assertEquals("spotify:playlist:p2", picks[1].key)
        assertNull(picks[1].artUrl)
        val many = (1..20).map { playlist("p$it", "Mix $it", it) }
        assertEquals(PicksMapping.KEEP, playlists(playlistsBody(*many.toTypedArray())).size)
    }

    @Test
    fun bestImageIsTheSmallestBigEnoughHttpsOne() {
        val imgs = listOf(SpotifyImage("https://a/640", 640, 640), SpotifyImage("https://a/300", 300, 300), SpotifyImage("https://a/64", 64, 64))
        assertEquals("https://a/300", PicksMapping.bestImage(imgs, 136))
        assertEquals("https://a/640", PicksMapping.bestImage(imgs, 400))
        assertEquals("nothing big enough: the largest", "https://a/640", PicksMapping.bestImage(imgs, 1000))
        assertNull("plain http is never fetched", PicksMapping.bestImage(listOf(SpotifyImage("http://a/300", 300, 300))))
        assertNull(PicksMapping.bestImage(null))
    }

    @Test
    fun upNextIsTheQueueKeyedByIdWithArtServedLocally() {
        val art = androidx.compose.ui.graphics.ImageBitmap(1, 1)
        val picks = PicksMapping.upNext(
            listOf(
                QueueItem("Night Drive", "Tidewater", art = art, id = 7),
                QueueItem("Not playable", null, id = QueueItem.NO_ID),
                QueueItem("Coastline", null, id = 9),
            ),
        )
        assertTrue(picks[0].key.startsWith("queue:7:") && picks[1].key.startsWith("queue:9:"))
        assertEquals(listOf(7L, 9L), picks.map { it.queueId })
        assertTrue(picks[0].artUrl!!.startsWith("queueart:7:"))
        assertNull(picks[1].artUrl)
        assertEquals("", picks[1].subtitle)
        assertTrue(picks.all { it.kind == Pick.Kind.QUEUE_ITEM })
        assertEquals(7L, PicksMapping.queueArtId(picks[0].artUrl!!))
        assertNull(PicksMapping.queueArtId("https://i.example.test/x"))
    }

    @Test
    fun aRenumberedQueueIdWithAnotherSongIsANewCoverWithItsOwnArt() {
        // Session apps renumber queue ids on a skip: id 1 was "Night Drive", now it is "Coastline" with other art.
        val oldArt = androidx.compose.ui.graphics.ImageBitmap(1, 1)
        val newArt = androidx.compose.ui.graphics.ImageBitmap(1, 1)
        val before = PicksMapping.upNext(listOf(QueueItem("Night Drive", "Tidewater", art = oldArt, id = 1))).single()
        val afterQueue = listOf(QueueItem("Coastline", "Quiet Pier", art = newArt, id = 1))
        val after = PicksMapping.upNext(afterQueue).single()
        assertTrue("a new cell, not the old composition", before.key != after.key)
        assertTrue("a new cache entry, not the old bitmap", before.artUrl != after.artUrl)
        assertTrue(PicksMapping.queueArt(afterQueue, after.artUrl!!) === newArt)
        assertNull("the old url never serves the new song's art under the old song's key", PicksMapping.queueArt(afterQueue, before.artUrl!!))
        // The same song keeps its key and url while the queue is re-read.
        assertEquals(after, PicksMapping.upNext(afterQueue).single())
    }

    @Test
    fun upNextUsesAnAllowlistedCdnUrlWhenTheAppSharesNoBitmap() {
        val picks = PicksMapping.upNext(
            listOf(
                QueueItem("Night Drive", "Tidewater", id = 4, artUrl = "https://i.scdn.co/image/ab12cd34"),
                QueueItem("Coastline", "Quiet Pier", id = 5, artUrl = "https://images.example.test/coastline.jpg"),
                QueueItem("Slow Burn", null, id = 6, artUrl = "http://i.scdn.co/image/ab12cd35"),
            ),
        )
        assertEquals("served by the cover cache as is", "https://i.scdn.co/image/ab12cd34", picks[0].artUrl)
        assertNull("not an image CDN we know: placeholder", picks[1].artUrl)
        assertNull("HTTPS only", picks[2].artUrl)
        assertNull(PicksMapping.queueArtId(picks[0].artUrl!!))
    }

    @Test
    fun aSharedBitmapStillWinsOverACdnUrl() {
        val art = androidx.compose.ui.graphics.ImageBitmap(1, 1)
        val pick = PicksMapping.upNext(listOf(QueueItem("Night Drive", "Tidewater", art = art, id = 4, artUrl = "https://i.scdn.co/image/ab12"))).single()
        assertTrue(pick.artUrl!!.startsWith(PicksMapping.QUEUE_ART_SCHEME))
    }

    @Test
    fun aRenumberedQueueIdNeverReusesAnotherSongsCdnArt() {
        // Id 1 was "Night Drive" with its image; after a skip id 1 is "Coastline" with its own image (or none).
        val before = PicksMapping.upNext(listOf(QueueItem("Night Drive", "Tidewater", id = 1, artUrl = "https://i.scdn.co/image/aaaa"))).single()
        val after = PicksMapping.upNext(listOf(QueueItem("Coastline", "Quiet Pier", id = 1, artUrl = "https://i.scdn.co/image/bbbb"))).single()
        val bare = PicksMapping.upNext(listOf(QueueItem("Coastline", "Quiet Pier", id = 1))).single()
        assertTrue(before.key != after.key)
        assertEquals("https://i.scdn.co/image/bbbb", after.artUrl)
        assertNull("no art of its own: the placeholder, never the old song's image", bare.artUrl)
    }
}
