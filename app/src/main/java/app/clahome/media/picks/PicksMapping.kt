package app.clahome.media.picks

import androidx.compose.ui.graphics.ImageBitmap
import app.clahome.core.QueueItem
import app.clahome.media.ArtUris
import app.clahome.media.spotify.PlayHistoryItem
import app.clahome.media.spotify.PlaylistsResponse
import app.clahome.media.spotify.RecentlyPlayedResponse
import app.clahome.media.spotify.SpotifyImage
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Web API responses and the media-session queue as the music card's covers. Pure, unit-tested.
 *
 * - Recent: newest first, one cover per track (the newest play wins), only tracks the car can play (spotify:track:
 *   uris; local files are skipped), at most [KEEP].
 * - Playlists: in Spotify's order (the owner's library order), subtitle "N songs", at most [KEEP].
 * - Up next: the session queue after the current song, keyed "queue:<id>:<song>"; its art (a bitmap the app shared,
 *   or a local URI the repository decoded) is served by [MusicPicks.cover] for the "queueart:<id>:<bitmap>" pseudo
 *   URL. Session apps renumber queue ids on track and queue changes, so both strings carry the song's identity too: a
 *   reused id with another song is a new cover cell and a new cached image, never the previous song's art. An item
 *   with no bitmap but an allowlisted CDN URL ([QueueItem.artUrl], [ArtUris.remote]) uses that URL as is: the image
 *   URL names the song's own art, whatever its queue id.
 */
internal object PicksMapping {
    /** Covers kept per list (the card shows 4, or 6 when nothing plays; the rest is headroom). */
    const val KEEP = 12

    /** Items asked for per request (the Web API maximum), before de-duplication. */
    const val FETCH_LIMIT = 50

    /** The largest cover the card draws (nothing playing: 136 px). Spotify's 300 px image is the one picked. */
    const val TARGET_ART_PX = 136

    const val QUEUE_KEY_PREFIX = "queue:"
    const val QUEUE_ART_SCHEME = "queueart:"
    private const val TRACK_URI_PREFIX = "spotify:track:"
    private const val PLAYLIST_URI_PREFIX = "spotify:playlist:"

    fun recent(response: RecentlyPlayedResponse, keep: Int = KEEP): List<Pick> {
        val plays = response.items.filterNotNull()
        // Spotify already returns newest first; sorting again (stable) guards against a reordered page.
        val newestFirst = plays.withIndex()
            .sortedWith(compareByDescending<IndexedValue<PlayHistoryItem>> { playedAtMs(it.value.playedAt) ?: Long.MIN_VALUE }.thenBy { it.index })
            .map { it.value }
        val seen = HashSet<String>()
        val out = ArrayList<Pick>(keep)
        for (play in newestFirst) {
            if (out.size >= keep) break
            val track = play.track ?: continue
            if (track.isLocal) continue
            val uri = track.uri?.trim()?.takeIf { it.startsWith(TRACK_URI_PREFIX) && it.length > TRACK_URI_PREFIX.length } ?: continue
            val title = track.name?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (!seen.add(uri)) continue
            val artists = track.artists.orEmpty().mapNotNull { it.name?.trim()?.takeIf(String::isNotEmpty) }.joinToString(", ")
            out += Pick(key = uri, title = title, subtitle = artists, artUrl = bestImage(track.album?.images), kind = Pick.Kind.TRACK)
        }
        return out
    }

    fun playlists(response: PlaylistsResponse, keep: Int = KEEP): List<Pick> {
        val seen = HashSet<String>()
        val out = ArrayList<Pick>(keep)
        for (p in response.items) {
            if (out.size >= keep) break
            if (p == null) continue
            val uri = p.uri?.trim()?.takeIf { it.startsWith(PLAYLIST_URI_PREFIX) && it.length > PLAYLIST_URI_PREFIX.length }
                ?: p.id?.trim()?.takeIf { it.isNotEmpty() }?.let { PLAYLIST_URI_PREFIX + it }
                ?: continue
            val title = p.name?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (!seen.add(uri)) continue
            val total = p.tracks?.total ?: p.items?.total
            out += Pick(key = uri, title = title, subtitle = songs(total), artUrl = bestImage(p.images), kind = Pick.Kind.PLAYLIST)
        }
        return out
    }

    /** "1 song", "38 songs"; empty when Spotify doesn't say. */
    fun songs(total: Int?): String = when {
        total == null || total < 0 -> ""
        total == 1 -> "1 song"
        else -> "$total songs"
    }

    /** The playable entries of Up next, in queue order. */
    fun upNext(queue: List<QueueItem>): List<Pick> = queue
        .filter { it.playable && it.title.isNotBlank() }
        .distinctBy { it.id }
        .map { item ->
            Pick(
                key = QUEUE_KEY_PREFIX + item.id + ":" + songHash(item),
                title = item.title,
                subtitle = item.artist.orEmpty(),
                artUrl = item.art?.let { QUEUE_ART_SCHEME + item.id + ":" + System.identityHashCode(it) }
                    ?: ArtUris.remote(item.artUrl),
                kind = Pick.Kind.QUEUE_ITEM,
                queueId = item.id,
            )
        }

    /** The queue id in a "queueart:<id>:<bitmap>" pseudo URL, or null. */
    fun queueArtId(url: String): Long? =
        if (url.startsWith(QUEUE_ART_SCHEME)) url.substring(QUEUE_ART_SCHEME.length).substringBefore(':').toLongOrNull() else null

    /** The art in the live [queue] that a "queueart:" [url] names: same id and the same bitmap, else null. */
    fun queueArt(queue: List<QueueItem>, url: String): ImageBitmap? {
        val id = queueArtId(url) ?: return null
        val art = queue.firstOrNull { it.id == id }?.art ?: return null
        return art.takeIf { url == QUEUE_ART_SCHEME + id + ":" + System.identityHashCode(it) }
    }

    private fun songHash(item: QueueItem): String =
        Integer.toHexString((item.title + '\u0000' + item.artist.orEmpty()).hashCode())

    /**
     * The smallest HTTPS image at least [targetPx] wide, else the largest; the first one when Spotify gives no sizes
     * (playlist mosaics often have none). null when there is no usable image.
     */
    fun bestImage(images: List<SpotifyImage>?, targetPx: Int = TARGET_ART_PX): String? {
        val usable = images.orEmpty().filter { it.url?.startsWith("https://") == true }
        if (usable.isEmpty()) return null
        val sized = usable.filter { (it.width ?: 0) > 0 }
        if (sized.isEmpty()) return usable.first().url
        return (sized.filter { it.width!! >= targetPx }.minByOrNull { it.width!! } ?: sized.maxBy { it.width!! }).url
    }

    private fun playedAtMs(value: String?): Long? = try {
        value?.let { Instant.parse(it.trim()).toEpochMilli() }
    } catch (e: DateTimeParseException) {
        null
    }
}
