package app.clahome.system.sendtocar

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLEncoder
import java.util.Locale

/** A destination accepted from the iPhone. Only ever turned into a `waze://` navigate intent. */
internal sealed interface RouteRequest {
    /** Display-only text for the "Route from iPhone" feedback. Never logged (it is a location). */
    val label: String

    /** `waze://?ll=…&navigate=yes` or `waze://?q=…&navigate=yes`. */
    fun wazeUri(): String

    data class Coordinates(val lat: Double, val lon: Double, override val label: String) : RouteRequest {
        override fun wazeUri(): String = String.format(Locale.US, "waze://?ll=%.6f,%.6f&navigate=yes", lat, lon)
    }

    data class Query(val text: String) : RouteRequest {
        override val label: String get() = text

        override fun wazeUri(): String = "waze://?q=${encode(text)}&navigate=yes"
    }

    companion object {
        /** RFC 3986 percent-encoding (spaces as %20, not '+'). */
        fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}

/**
 * Strict parser for what the iPhone Shortcut posts (docs/REQUIREMENTS.md C6). Accepts ONLY:
 *  1. Waze links: `waze.com/ul…` / `www.waze.com/ul…` / `ul.waze.com…` (with `ll=`, `q=`, or the `/ul/h<geohash>`
 *     short form) and `waze.com/live-map/directions?to=ll.<lat>,<lon>`;
 *  2. `ll=lat,lon` coordinates anywhere in the text (this is how Apple Maps share links carry them), or a bare
 *     `lat, lon` pair;
 *  3. a plain address or search query with no URL in it.
 * Everything else is rejected. Nothing is ever opened as a URL: the result only parameterises a `waze://`
 * intent that is package-targeted at Waze.
 */
internal object RouteParser {
    const val MAX_QUERY_CHARS = 200

    private val WAZE_HOSTS = setOf("waze.com", "www.waze.com", "ul.waze.com")
    private val URL = Regex("""(?i)\bhttps?://[^\s<>"]+""")
    private val TRAILING_PUNCTUATION = ".,;:!?)]}'\"»”’"
    private val LL_PARAM = Regex("""(?i)(?:^|[?&\s])ll=\s*(-?\d{1,2}(?:\.\d+)?)\s*(?:,|%2C)\s*(-?\d{1,3}(?:\.\d+)?)(?![\w.])""")
    private val BARE_PAIR = Regex("""^\s*(-?\d{1,2}\.\d+)\s*,\s*(-?\d{1,3}\.\d+)\s*$""")
    private val LABEL_EDGES = Regex("""^[\s:;,.\-–—|]+|[\s:;,.\-–—|]+$""")
    private val PAIR = Regex("""^\s*(-?\d{1,2}(?:\.\d+)?)\s*,\s*(-?\d{1,3}(?:\.\d+)?)\s*$""")
    private val LIVE_MAP_TO = Regex("""^ll\.(-?\d{1,2}(?:\.\d+)?),(-?\d{1,3}(?:\.\d+)?)$""")
    private val GEOHASH = Regex("""^h([0-9b-hjkmnp-z]{4,12})$""")

    /** Scheme-like words that never belong in a destination query. */
    private val SCHEME_WORD = Regex(
        """(?i)\b(?:intent|javascript|file|content|data|tel|sms|smsto|mailto|market|waze|geo|https?|ftp|ws|wss|android-app|vnd\.[a-z.]+)\s*:""",
    )

    fun parse(raw: String): RouteRequest? {
        if (raw.any { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }) return null
        val text = raw.replace(Regex("""\s+"""), " ").trim()
        if (text.isEmpty()) return null

        val urls = URL.findAll(text).map { it.value.trimEnd { c -> c in TRAILING_PUNCTUATION } }.toList()
        // 1. A Waze link anywhere in the shared text ("Meet me here: https://waze.com/ul/h…").
        for (u in urls) {
            val url = u.toHttpUrlOrNull() ?: continue
            if (url.host.lowercase(Locale.ROOT) in WAZE_HOSTS) fromWazeUrl(url, text)?.let { return it }
        }
        // 2. Coordinates: `ll=lat,lon` anywhere (also inside non-Waze links, which are never opened), or a bare pair.
        LL_PARAM.find(text)?.let { m ->
            return coordinates(m.groupValues[1], m.groupValues[2], labelOutside(text, urls + m.value.trim()))
        }
        BARE_PAIR.find(text)?.let { m -> return coordinates(m.groupValues[1], m.groupValues[2], null) }
        // 3. A plain address or query, only if there is no link at all.
        if (urls.isNotEmpty() || text.contains("://")) return null
        return query(text)
    }

    private fun fromWazeUrl(url: HttpUrl, text: String): RouteRequest? {
        val host = url.host.lowercase(Locale.ROOT)
        val segments = url.pathSegments.filter { it.isNotEmpty() }
        val label = labelOutside(text, listOf(url.toString()))
        val isUl = host == "ul.waze.com" || segments.firstOrNull() == "ul"
        if (isUl) {
            url.queryParameter("ll")?.let { ll -> PAIR.find(ll)?.let { m -> return coordinates(m.groupValues[1], m.groupValues[2], label) } }
            // Short form: waze.com/ul/h<geohash>
            segments.getOrNull(1)?.let { seg ->
                GEOHASH.find(seg.lowercase(Locale.ROOT))?.let { m ->
                    val (lat, lon) = Geohash.decode(m.groupValues[1]) ?: return null
                    return coordinates(lat, lon, label)
                }
            }
            url.queryParameter("q")?.let { q -> return query(q) }
            return null
        }
        if (segments.take(2) == listOf("live-map", "directions")) {
            url.queryParameter("to")?.let { to -> LIVE_MAP_TO.find(to)?.let { m -> return coordinates(m.groupValues[1], m.groupValues[2], label) } }
        }
        return null
    }

    private fun coordinates(lat: String, lon: String, label: String?): RouteRequest? {
        val la = lat.toDoubleOrNull() ?: return null
        val lo = lon.toDoubleOrNull() ?: return null
        return coordinates(la, lo, label)
    }

    private fun coordinates(lat: Double, lon: Double, label: String?): RouteRequest? {
        if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        if (lat == 0.0 && lon == 0.0) return null // "Null Island": a failed location lookup, not a destination.
        val shown = label?.takeIf { it.isNotBlank() } ?: String.format(Locale.US, "%.5f, %.5f", lat, lon)
        return RouteRequest.Coordinates(lat, lon, shown.take(MAX_QUERY_CHARS))
    }

    private fun query(raw: String): RouteRequest? {
        val q = raw.replace(Regex("""\s+"""), " ").trim()
        if (q.length < 2 || q.length > MAX_QUERY_CHARS) return null
        if (q.none { it.isLetterOrDigit() }) return null
        if (SCHEME_WORD.containsMatchIn(q) || q.contains("://")) return null
        return RouteRequest.Query(q)
    }

    /** The shared text around the link (e.g. a place name), used only as the on-screen label. */
    private fun labelOutside(text: String, removals: List<String>): String? {
        var rest = text
        removals.forEach { rest = rest.replace(it, " ") }
        rest = rest.replace(URL, " ").replace(Regex("""\s+"""), " ").replace(LABEL_EDGES, "")
        return rest.takeIf { it.length >= 2 && it.any(Char::isLetter) }?.take(MAX_QUERY_CHARS)
    }
}

/** Geohash decoding (the `/ul/h<geohash>` form of Waze share links). Returns the cell centre. */
internal object Geohash {
    private const val ALPHABET = "0123456789bcdefghjkmnpqrstuvwxyz"

    fun decode(hash: String): Pair<Double, Double>? {
        if (hash.isEmpty() || hash.length > 12) return null
        var latLo = -90.0
        var latHi = 90.0
        var lonLo = -180.0
        var lonHi = 180.0
        var even = true
        for (c in hash.lowercase(Locale.ROOT)) {
            val v = ALPHABET.indexOf(c)
            if (v < 0) return null
            for (bit in 4 downTo 0) {
                val on = (v shr bit) and 1 == 1
                if (even) {
                    val mid = (lonLo + lonHi) / 2
                    if (on) lonLo = mid else lonHi = mid
                } else {
                    val mid = (latLo + latHi) / 2
                    if (on) latLo = mid else latHi = mid
                }
                even = !even
            }
        }
        return (latLo + latHi) / 2 to (lonLo + lonHi) / 2
    }
}
