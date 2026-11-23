package app.clahome.media

import app.clahome.media.ArtUris.Rank
import app.clahome.media.ArtUris.TrackArt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which art a media app's URIs give us, and what the logs say about it (fictional URLs only). */
class ArtUrisTest {

    @Test
    fun allowlistedCdnHttpsUrlsAreUsed() {
        for (url in listOf(
            "https://i.scdn.co/image/ab12cd34ef56ab12cd34ef56",
            "https://mosaic.scdn.co/300/ab12cd34",
            "https://image-cdn-ak.spotifycdn.com/image/ab12cd34",
            "https://lh3.googleusercontent.com/fictional-art=w544-h544",
            "https://yt3.ggpht.com/fictional-art",
            "https://i.ytimg.com/vi/fictional/hqdefault.jpg",
            "HTTPS://I.SCDN.CO/image/ab12",
        )) {
            assertTrue(url, ArtUris.remote(url) != null)
        }
        assertEquals("https://i.scdn.co/image/ab12cd34", ArtUris.remote("  https://i.scdn.co/image/ab12cd34 "))
    }

    @Test
    fun otherHostsPlainHttpAndOddUrlsAreIgnored() {
        for (url in listOf(
            "https://images.example.test/art.jpg",
            "https://scdn.co.example.test/art.jpg",
            "https://evilscdn.co/art.jpg",
            "https://lh4.googleusercontent.com/art", // only lh3 is an image host we know
            "http://i.scdn.co/image/ab12",
            "https://i.scdn.co:8443/image/ab12",
            "https://user:pw@i.scdn.co/image/ab12",
            "content://com.example.music.art/1",
            "ftp://i.scdn.co/x",
            "not a url",
            "",
            null,
        )) {
            assertNull(url, ArtUris.remote(url))
        }
    }

    @Test
    fun spotifyImageUrisAreTheirCdnImage() {
        assertEquals("https://i.scdn.co/image/ab67616d0000b273deadbeef", ArtUris.remote("spotify:image:AB67616D0000B273DEADBEEF"))
        assertNull("not a hex image id", ArtUris.remote("spotify:image:../../x"))
        assertNull(ArtUris.remote("spotify:track:abc"))
    }

    @Test
    fun localUrisAreContentOrAndroidResource() {
        assertTrue(ArtUris.isLocal("content://com.example.music.art/7"))
        assertTrue(ArtUris.isLocal("android.resource://com.example.music/drawable/cover"))
        assertFalse(ArtUris.isLocal("https://i.scdn.co/image/ab12"))
        assertFalse(ArtUris.isLocal("file:///sdcard/cover.jpg"))
        assertFalse(ArtUris.isLocal(null))
    }

    @Test
    fun aBitmapStillWinsThenLocalThenAllowlistedHttps() {
        val https = "https://i.scdn.co/image/ab12"
        val local = "content://com.example.music.art/7"
        assertEquals(TrackArt.Bitmap, ArtUris.track(hasBitmap = true, uris = listOf(https, local)))
        assertEquals(TrackArt.Local(local), ArtUris.track(hasBitmap = false, uris = listOf(https, local)))
        assertEquals(TrackArt.Remote(https), ArtUris.track(hasBitmap = false, uris = listOf(null, "https://images.example.test/x", https)))
        assertEquals(TrackArt.None, ArtUris.track(hasBitmap = false, uris = listOf(null, "https://images.example.test/x", "")))
    }

    @Test
    fun currentTrackHttpsFallbackIsReplacedByALaterBitmapButNotRefetched() {
        // First metadata update: CDN art only. It loads.
        assertTrue(ArtUris.replaces(Rank.REMOTE, current = Rank.NONE, loadedOrLoading = false))
        // The same CDN art in the next update (every playback callback re-publishes) isn't fetched again.
        assertFalse(ArtUris.replaces(Rank.REMOTE, current = Rank.REMOTE, loadedOrLoading = true))
        // A later update with a bitmap (or a local URI) wins over the CDN art, loading or loaded.
        assertTrue(ArtUris.replaces(Rank.LOCAL, current = Rank.REMOTE, loadedOrLoading = true))
        // A bitmap that is loaded isn't swapped for CDN art; an update without art keeps what is shown.
        assertFalse(ArtUris.replaces(Rank.REMOTE, current = Rank.LOCAL, loadedOrLoading = true))
        assertFalse(ArtUris.replaces(Rank.NONE, current = Rank.REMOTE, loadedOrLoading = true))
        assertFalse(ArtUris.replaces(Rank.NONE, current = Rank.NONE, loadedOrLoading = false))
    }

    @Test
    fun logKindsCarrySchemeAndHostOnly() {
        assertEquals("bitmap", ArtUris.kind(hasBitmap = true, uri = "https://i.scdn.co/image/ab12"))
        assertEquals("none", ArtUris.kind(hasBitmap = false, uri = null))
        assertEquals("https i.scdn.co", ArtUris.kind(false, "https://i.scdn.co/image/ab12cd34?fictional=1"))
        assertEquals("https images.example.test (not allowed)", ArtUris.kind(false, "https://images.example.test/a/b.jpg"))
        assertEquals("http i.scdn.co (not allowed)", ArtUris.kind(false, "http://i.scdn.co/image/ab12"))
        assertEquals("content com.example.music.art", ArtUris.kind(false, "content://com.example.music.art/track/7"))
        assertEquals("android.resource com.example.music", ArtUris.kind(false, "android.resource://com.example.music/drawable/x"))
        assertEquals("spotify image", ArtUris.kind(false, "spotify:image:ab12cd34ef56ab12"))
        assertEquals("file", ArtUris.kind(false, "file:///sdcard/Fictional Song.jpg"))
        assertEquals("unknown", ArtUris.kind(false, "Fictional Song Title"))
    }
}
