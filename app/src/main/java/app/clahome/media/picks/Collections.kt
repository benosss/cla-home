package app.clahome.media.picks

import app.clahome.media.spotify.AlbumDetail
import app.clahome.media.spotify.AlbumTrackPage
import app.clahome.media.spotify.PlayerState
import app.clahome.media.spotify.PlaylistDetail
import app.clahome.media.spotify.PlaylistTrackPage
import app.clahome.media.spotify.SpotifyTrack

/** One song of an opened playlist or album (the Media page's rows). [uri] is a spotify:track: (or :episode:) uri. */
data class Song(
    val uri: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    /** The row's small art (about 64 px). */
    val artUrl: String?,
)

/** A playlist or an album opened on the Media page. [songs] grows page by page until [complete]. */
data class SongCollection(
    val uri: String,
    val kind: Kind,
    val title: String,
    /** The header's cover (about 300 px). */
    val artUrl: String?,
    /** "Velvet Static, Tidewater and more" (a playlist) or the album's artists. */
    val artists: String,
    /** How many songs Spotify says it has (may exceed [songs] while pages load, or past [CollectionMapping.MAX_SONGS]). */
    val total: Int,
    val songs: List<Song>,
    val complete: Boolean,
) {
    enum class Kind { PLAYLIST, ALBUM }

    val durationMs: Long get() = songs.sumOf { it.durationMs }
}

/** What the Media page shows for an opened playlist or album. */
sealed interface CollectionState {
    data object Loading : CollectionState
    data class Ready(val collection: SongCollection) : CollectionState

    /** Signed out, or the token can't read playlists: the page offers the existing sign-in. */
    data object NeedsSignIn : CollectionState

    /** Can't load it now ([reason]); a cached copy, if any, is in [Ready] instead. */
    data class Unavailable(val reason: Reason) : CollectionState

    enum class Reason { OFFLINE, NOT_FOUND, ERROR }
}

/** The playlist or album the car's Spotify playback was started from, and the song playing (`GET /me/player`). */
data class PlayingContext(val contextUri: String?, val trackUri: String?, val trackTitle: String?)

/**
 * Web API playlists and albums as the Media page's lists, and the page's two-column layout. Pure, unit-tested.
 *
 * - Songs keep Spotify's order; local files, null entries and items without a playable uri are skipped. Playlist rows
 *   use each song's album art; album rows the album's own.
 * - A playlist's artist line names its two most frequent artists ("A, B and more" when there are others).
 * - The list shows two columns, column-major in blocks of [ROWS_PER_BLOCK] rows: songs 1-5 down the left, 6-10 down
 *   the right, then 11-15 left and 16-20 right below them, and so on. Both columns scroll together.
 */
internal object CollectionMapping {
    /** Songs loaded per collection at most (a long "liked" style playlist would otherwise cost many requests). */
    const val MAX_SONGS = 500

    /** Rows per block of the two-column layout: one screenful (the list shows five rows). */
    const val ROWS_PER_BLOCK = 5

    /** Songs per block: [ROWS_PER_BLOCK] in each of the two columns. */
    const val BLOCK = 2 * ROWS_PER_BLOCK

    /** The header's cover is 192 px; the row art 56 px. */
    const val HEADER_ART_PX = 192
    const val ROW_ART_PX = 56

    private const val PLAYLIST_PREFIX = "spotify:playlist:"
    private const val ALBUM_PREFIX = "spotify:album:"

    /** The kind and id of a spotify:playlist: or spotify:album: uri; null for anything else. */
    fun parse(uri: String?): Pair<SongCollection.Kind, String>? {
        val u = uri?.trim() ?: return null
        val (kind, rest) = when {
            u.startsWith(PLAYLIST_PREFIX) -> SongCollection.Kind.PLAYLIST to u.removePrefix(PLAYLIST_PREFIX)
            u.startsWith(ALBUM_PREFIX) -> SongCollection.Kind.ALBUM to u.removePrefix(ALBUM_PREFIX)
            else -> return null
        }
        val id = rest.takeWhile { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
        return if (id.isEmpty() || id.length != rest.length) null else kind to id
    }

    /** The playing context, kept only when it is a playlist or album the page can open. */
    fun playing(state: PlayerState?): PlayingContext? {
        if (state == null) return null
        val context = state.context?.uri?.takeIf { parse(it) != null }
        return PlayingContext(context, state.item?.uri, state.item?.name)
    }

    fun songsOf(page: PlaylistTrackPage?): List<Song> = page?.items.orEmpty().mapNotNull { entry -> song(entry?.song, albumArt = null) }

    fun songsOf(page: AlbumTrackPage?, albumArt: String?): List<Song> = page?.items.orEmpty().mapNotNull { song(it, albumArt) }

    private fun song(track: SpotifyTrack?, albumArt: String?): Song? {
        if (track == null || track.isLocal) return null
        val uri = track.uri?.trim()?.takeIf { (it.startsWith("spotify:track:") || it.startsWith("spotify:episode:")) && it.count { c -> c == ':' } == 2 } ?: return null
        val title = track.name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val artist = track.artists.orEmpty().mapNotNull { it.name?.trim()?.takeIf(String::isNotEmpty) }.joinToString(", ")
        return Song(uri, title, artist, (track.durationMs ?: 0L).coerceAtLeast(0L), albumArt ?: PicksMapping.bestImage(track.album?.images, ROW_ART_PX))
    }

    /** A playlist from its object and every page loaded so far ([more]: pages after the first). */
    fun playlist(uri: String, detail: PlaylistDetail, more: List<Song> = emptyList(), complete: Boolean): SongCollection {
        val songs = (songsOf(detail.page) + more).take(MAX_SONGS)
        return SongCollection(
            uri = uri,
            kind = SongCollection.Kind.PLAYLIST,
            title = detail.name?.trim()?.takeIf { it.isNotEmpty() } ?: "Playlist",
            artUrl = PicksMapping.bestImage(detail.images, HEADER_ART_PX),
            artists = artistSummary(songs),
            total = detail.page?.total ?: songs.size,
            songs = songs,
            complete = complete,
        )
    }

    fun album(uri: String, detail: AlbumDetail, more: List<Song> = emptyList(), complete: Boolean): SongCollection {
        val art = PicksMapping.bestImage(detail.images, HEADER_ART_PX)
        val songs = (songsOf(detail.tracks, PicksMapping.bestImage(detail.images, ROW_ART_PX)) + more).take(MAX_SONGS)
        return SongCollection(
            uri = uri,
            kind = SongCollection.Kind.ALBUM,
            title = detail.name?.trim()?.takeIf { it.isNotEmpty() } ?: "Album",
            artUrl = art,
            artists = detail.artists.orEmpty().mapNotNull { it.name?.trim()?.takeIf(String::isNotEmpty) }.joinToString(", "),
            total = detail.tracks?.total ?: detail.totalTracks ?: songs.size,
            songs = songs,
            complete = complete,
        )
    }

    /** The two most frequent artists (first appearance breaks ties), "and more" when there are others. */
    fun artistSummary(songs: List<Song>): String {
        val counts = LinkedHashMap<String, Int>()
        for (s in songs) for (a in s.artist.split(", ")) if (a.isNotBlank()) counts[a] = (counts[a] ?: 0) + 1
        if (counts.isEmpty()) return ""
        val top = counts.entries.withIndex()
            .sortedWith(compareByDescending<IndexedValue<Map.Entry<String, Int>>> { it.value.value }.thenBy { it.index })
            .take(2)
            .map { it.value.key }
        return top.joinToString(", ") + if (counts.size > 2) " and more" else ""
    }

    /** The header's meta line: "Velvet Static, Tidewater and more · 48 songs · 2 h 51 min" (the length once all loaded). */
    fun meta(c: SongCollection): String = listOfNotNull(
        c.artists.takeIf { it.isNotBlank() },
        PicksMapping.songs(c.total).takeIf { it.isNotBlank() },
        if (c.complete && c.durationMs > 0) length(c.durationMs) else null,
    ).joinToString(" · ")

    /** "2 h 51 min", "42 min", "1 h". */
    fun length(ms: Long): String {
        val min = ((ms + 30_000) / 60_000).toInt()
        val h = min / 60
        val m = min % 60
        return when {
            h == 0 -> "$m min"
            m == 0 -> "$h h"
            else -> "$h h $m min"
        }
    }

    /** "3:18". */
    fun duration(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    // ---- The two-column layout ----

    /** How many rows (each a left and a right song) [count] songs take. */
    fun rowCount(count: Int): Int {
        if (count <= 0) return 0
        val fullBlocks = count / BLOCK
        val rest = count % BLOCK
        return fullBlocks * ROWS_PER_BLOCK + minOf(rest, ROWS_PER_BLOCK)
    }

    /** The song index in [row]'s left ([column] 0) or right (1) cell, or -1 when that cell is empty. */
    fun songAt(row: Int, column: Int, count: Int): Int {
        val i = row / ROWS_PER_BLOCK * BLOCK + column * ROWS_PER_BLOCK + row % ROWS_PER_BLOCK
        return if (row < 0 || column !in 0..1 || i >= count) -1 else i
    }

    /** The row song [index] sits in. */
    fun rowOf(index: Int): Int = index / BLOCK * ROWS_PER_BLOCK + index % BLOCK % ROWS_PER_BLOCK

    /** The songs in display order: row by row, left then right (the knob walks them by number instead). */
    fun columnMajor(count: Int): List<Int> = (0 until rowCount(count)).flatMap { r -> listOf(songAt(r, 0, count), songAt(r, 1, count)).filter { it >= 0 } }

    /**
     * The song to scroll to and highlight: the playing one, by its uri when known ([trackUri]), else by its title (and
     * artist when given) as the car's media session reports it. -1 when it isn't in [songs].
     */
    fun targetIndex(songs: List<Song>, trackUri: String?, title: String?, artist: String?): Int {
        if (trackUri != null) {
            val byUri = songs.indexOfFirst { it.uri == trackUri }
            if (byUri >= 0) return byUri
        }
        val t = title?.trim()?.takeIf { it.isNotEmpty() } ?: return -1
        val sameTitle = songs.withIndex().filter { it.value.title.equals(t, ignoreCase = true) }
        if (sameTitle.isEmpty()) return -1
        val a = artist?.trim().orEmpty()
        if (a.isNotEmpty()) sameTitle.firstOrNull { s -> s.value.artist.split(", ").any { it.equals(a, ignoreCase = true) } || s.value.artist.equals(a, ignoreCase = true) }?.let { return it.index }
        return sameTitle.first().index
    }

    /**
     * The first row to show for song [index]: the top while its row is on the first screen with a row below it, else
     * its row with one row of context above (the top for -1).
     */
    fun scrollRow(index: Int): Int {
        if (index < 0) return 0
        val row = rowOf(index)
        return if (row < ROWS_PER_BLOCK - 1) 0 else row - 1
    }
}
