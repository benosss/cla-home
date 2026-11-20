package app.clahome.system.sendtocar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteParserTest {

    private fun coords(text: String): RouteRequest.Coordinates =
        RouteParser.parse(text) as? RouteRequest.Coordinates ?: throw AssertionError("expected coordinates")

    private fun query(text: String): RouteRequest.Query =
        RouteParser.parse(text) as? RouteRequest.Query ?: throw AssertionError("expected a query")

    @Test
    fun wazeUlLinkWithCoordinates() {
        val r = coords("https://waze.com/ul?ll=51.50135,-0.14189&navigate=yes&zoom=17")
        assertEquals(51.50135, r.lat, 1e-9)
        assertEquals(-0.14189, r.lon, 1e-9)
        assertEquals("waze://?ll=51.501350,-0.141890&navigate=yes", r.wazeUri())
        // Encoded comma, www host, ul.waze.com host.
        assertEquals(48.8584, coords("https://www.waze.com/ul?ll=48.8584%2C2.2945&navigate=yes").lat, 1e-9)
        assertEquals(2.2945, coords("https://ul.waze.com/ul?place=ChIJ123&ll=48.8584%2C2.2945&navigate=yes").lon, 1e-9)
    }

    @Test
    fun wazeShortLinkWithGeohashInsideSharedText() {
        // "ezs42" is the textbook geohash for (42.605, -5.603).
        val r = coords("Meet me at the café: https://waze.com/ul/hezs42.")
        assertEquals(42.6, r.lat, 0.03)
        assertEquals(-5.6, r.lon, 0.03)
        assertEquals("Meet me at the café", r.label)
        assertTrue(r.wazeUri().startsWith("waze://?ll=42.6"))
    }

    @Test
    fun wazeQueryLinkAndLiveMap() {
        assertEquals("Big Ben London", query("https://waze.com/ul?q=Big%20Ben%20London&navigate=yes").text)
        val live = coords("https://www.waze.com/live-map/directions?to=ll.51.5007%2C-0.1246")
        assertEquals(51.5007, live.lat, 1e-9)
    }

    @Test
    fun coordinatesFromLlAnywhereOrABarePair() {
        // Apple Maps share: the link is never opened, only its ll= is used.
        val apple = coords("Big Ben https://maps.apple.com/?address=Westminster&ll=51.500729,-0.124625&q=Big%20Ben")
        assertEquals(51.500729, apple.lat, 1e-9)
        assertEquals("Big Ben", apple.label)
        assertEquals(-33.8568, coords("ll=-33.8568,151.2153").lat, 1e-9)
        assertEquals(151.2153, coords(" -33.8568, 151.2153 ").lon, 1e-9)
    }

    @Test
    fun plainAddressBecomesAnEncodedQuery() {
        val q = query("  10 Downing Street,\n London  ")
        assertEquals("10 Downing Street, London", q.text)
        assertEquals("waze://?q=10%20Downing%20Street%2C%20London&navigate=yes", q.wazeUri())
        // Characters that could break out of the query are percent-encoded.
        assertEquals("waze://?q=A%26B%3Fx%3D1%23f&navigate=yes", query("A&B?x=1#f").wazeUri())
    }

    @Test
    fun rejectsEverythingElse() {
        val rejected = listOf(
            "",
            "   ",
            "https://evil.example/ul?ll=1,2x", // non-Waze link without a valid ll=
            "https://evil.example/phish",
            "Go here https://bit.ly/abc", // text plus a non-Waze link: never used as a query
            "https://waze.com.evil.example/ul?ll=51.5,-0.1x",
            "https://waze.com/ul?place=ChIJ123", // a Waze link without a usable destination
            "https://waze.com/about",
            "javascript:alert(1)",
            "intent://scan/#Intent;scheme=zxing;end",
            "file:///sdcard/x",
            "tel:+441234",
            "ll=95.0,10.0", // latitude out of range
            "ll=10.0,190.0", // longitude out of range
            "0.0, 0.0", // Null Island
            "?!",
            "a".repeat(RouteParser.MAX_QUERY_CHARS + 1),
            "Main St\u0000",
        )
        rejected.forEach { assertNull("should reject: ${it.take(40)}", RouteParser.parse(it)) }
    }

    @Test
    fun lookalikeHostIsNotWaze() {
        // Not a Waze host and its ll= is malformed, so nothing at all is accepted.
        assertNull(RouteParser.parse("https://notwaze.com/ul?q=Somewhere"))
    }

    @Test
    fun geohashDecoding() {
        val (lat, lon) = Geohash.decode("u4pruydqqvj")!!
        assertEquals(57.64911, lat, 1e-4)
        assertEquals(10.40744, lon, 1e-4)
        assertNull(Geohash.decode("abc!"))
        assertNull(Geohash.decode(""))
    }
}
