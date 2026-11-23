package app.clahome.media

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where a media app's art can come from, and which of it we use. Pure, unit-tested.
 *
 * - A bitmap the app shares (metadata ART / ALBUM_ART, a queue item's iconBitmap) always wins.
 * - Local URIs (content://, android.resource://) are decoded on the unit, bounded and in software memory.
 * - Remote art is HTTPS on an image CDN in [REMOTE_HOSTS] only, loaded through the music card's cover cache
 *   ([app.clahome.media.picks.CoverLoader]). `spotify:image:<hex id>` is the same image as `https://i.scdn.co/image/<id>`.
 * - Anything else (http, other hosts, unknown schemes) is ignored.
 *
 * [kind] describes a source for the logs: scheme and host only, never the path, query, title or id.
 */
internal object ArtUris {

    enum class Rank { NONE, REMOTE, LOCAL }

    /** Which art a track's metadata offers, best first. */
    sealed interface TrackArt {
        val rank: Rank

        data object Bitmap : TrackArt { override val rank = Rank.LOCAL }
        data class Local(val uri: String) : TrackArt { override val rank = Rank.LOCAL }
        data class Remote(val url: String) : TrackArt { override val rank = Rank.REMOTE }
        data object None : TrackArt { override val rank = Rank.NONE }
    }

    const val SCHEME_CONTENT = "content"
    const val SCHEME_ANDROID_RESOURCE = "android.resource"
    val LOCAL_SCHEMES = setOf(SCHEME_CONTENT, SCHEME_ANDROID_RESOURCE)

    /** Exact hosts, and suffixes (".scdn.co" matches i.scdn.co and mosaic.scdn.co). */
    private val REMOTE_HOSTS = setOf("i.scdn.co", "lh3.googleusercontent.com", "i.ytimg.com")
    private val REMOTE_HOST_SUFFIXES = listOf(".scdn.co", ".spotifycdn.com", ".ggpht.com")

    private const val SPOTIFY_IMAGE = "spotify:image:"
    private val SPOTIFY_IMAGE_ID = Regex("[0-9a-fA-F]{16,64}")

    fun scheme(uri: String?): String? =
        uri?.trim()?.substringBefore(':', missingDelimiterValue = "")?.lowercase()?.takeIf { it.isNotEmpty() }

    fun isLocal(uri: String?): Boolean = scheme(uri) in LOCAL_SCHEMES

    fun isAllowedHost(host: String): Boolean {
        val h = host.lowercase()
        return h in REMOTE_HOSTS || REMOTE_HOST_SUFFIXES.any { h.endsWith(it) }
    }

    /** The HTTPS URL to load for [uri] when it is allowlisted remote art, else null. */
    fun remote(uri: String?): String? {
        val s = uri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (s.startsWith(SPOTIFY_IMAGE, ignoreCase = true)) {
            val id = s.substring(SPOTIFY_IMAGE.length)
            return if (SPOTIFY_IMAGE_ID.matches(id)) "https://i.scdn.co/image/${id.lowercase()}" else null
        }
        val url = s.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return if (isAllowedHost(url.host)) url.toString() else null
    }

    /** The best art of a track: a bitmap, else the first local URI, else the first allowlisted remote one. */
    fun track(hasBitmap: Boolean, uris: List<String?>): TrackArt {
        if (hasBitmap) return TrackArt.Bitmap
        uris.firstOrNull(::isLocal)?.let { return TrackArt.Local(it!!.trim()) }
        uris.firstNotNullOfOrNull(::remote)?.let { return TrackArt.Remote(it) }
        return TrackArt.None
    }

    /**
     * Whether a metadata update for the same track starts a new load: only for better art than what is loaded or
     * loading (a bitmap that arrives after a CDN load replaces it; the same CDN art isn't fetched again).
     */
    fun replaces(offered: Rank, current: Rank, loadedOrLoading: Boolean): Boolean =
        offered != Rank.NONE && (!loadedOrLoading || offered > current)

    /** "bitmap", "content", "https i.scdn.co", "spotify image", "none", …: scheme and host only, safe for release logs. */
    fun kind(hasBitmap: Boolean, uri: String?): String {
        if (hasBitmap) return "bitmap"
        val s = uri?.trim()?.takeIf { it.isNotEmpty() } ?: return "none"
        if (s.startsWith(SPOTIFY_IMAGE, ignoreCase = true)) return "spotify image"
        val scheme = scheme(s) ?: return "unknown"
        if (scheme == "https" || scheme == "http") {
            val host = s.toHttpUrlOrNull()?.host ?: return "$scheme (bad url)"
            return "$scheme $host${if (scheme == "https" && isAllowedHost(host)) "" else " (not allowed)"}"
        }
        // A scheme is letters, digits, + - . only (RFC 3986); anything else is logged as unknown, never echoed.
        if (scheme.length > 24 || !scheme.all { it.isLetterOrDigit() || it in "+-." }) return "unknown"
        if (scheme !in LOCAL_SCHEMES) return scheme
        // A provider authority is an app's name space (e.g. "com.example.music.art"), not user data.
        val authority = s.substringAfter("://", "").substringBefore('/')
        return if (authority.isNotEmpty() && authority.length <= 64 && authority.all { it.isLetterOrDigit() || it in "._-" }) "$scheme $authority" else scheme
    }
}
