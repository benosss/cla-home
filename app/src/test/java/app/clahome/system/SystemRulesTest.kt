package app.clahome.system

import app.clahome.core.Maneuver
import app.clahome.core.WeatherCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemRulesTest {

    @Test
    fun iphoneHotspotIsDetectedBySubnetOrSsid() {
        assertTrue(NetworkRules.isIphoneHotspot(listOf(byteArrayOf(172.toByte(), 20, 10, 3)), null))
        assertFalse(NetworkRules.isIphoneHotspot(listOf(byteArrayOf(172.toByte(), 20, 10, 17)), null))
        assertFalse(NetworkRules.isIphoneHotspot(listOf(byteArrayOf(192.toByte(), 168.toByte(), 1, 20)), "\"HomeWifi\""))
        assertTrue(NetworkRules.isIphoneHotspot(emptyList(), "\"Bhavish’s iPhone\""))
    }

    @Test
    fun mobileGenerations() {
        assertEquals("4G", NetworkRules.generation(android.telephony.TelephonyManager.NETWORK_TYPE_LTE))
        assertEquals("3G", NetworkRules.generation(android.telephony.TelephonyManager.NETWORK_TYPE_HSPAP))
        assertEquals("2G", NetworkRules.generation(android.telephony.TelephonyManager.NETWORK_TYPE_EDGE))
        assertNull(NetworkRules.generation(0))
    }

    @Test
    fun openMeteoParsingAndCodes() {
        val body = """{"latitude":51.5,"current":{"time":"2026-11-20T17:00","interval":900,"temperature_2m":8.4,"weather_code":2,"is_day":0}}"""
        val (w, code) = OpenMeteo.parse(body, nowWallMs = 42)!!
        assertEquals(8.4f, w.tempC!!, 1e-4f)
        assertEquals(WeatherCondition.PARTLY_CLOUDY, w.condition)
        assertEquals("Partly cloudy", w.label)
        assertFalse(w.isDay)
        assertEquals(2, code)
        assertEquals(42L, w.updatedAtWallMs)
        assertNull(OpenMeteo.parse("""{"current":{}}""", 0))
        assertEquals(WeatherCondition.THUNDERSTORM, OpenMeteo.describe(95).first)
        assertEquals("Showers", OpenMeteo.describe(81).second)
        assertEquals(WeatherCondition.UNKNOWN, OpenMeteo.describe(1234).first)
        val cached = OpenMeteo.decode(OpenMeteo.encode(w, code))!!
        assertEquals(w.copy(stale = false), cached.first)
        assertTrue(OpenMeteo.url(51.5, -0.12).startsWith("https://api.open-meteo.com/"))
    }

    @Test
    fun wazeNotificationsBecomeNextTurns() {
        val a = NextTurnParser.parse("Turn right", "300 m · Queen Victoria Street", 7)!!
        assertEquals(Maneuver.RIGHT, a.maneuver)
        assertEquals("300 m", a.distanceLabel)
        assertEquals("Queen Victoria Street", a.street)
        val b = NextTurnParser.parse("In 1.2 km", "Keep left onto A40", 7)!!
        assertEquals(Maneuver.SLIGHT_LEFT, b.maneuver)
        assertEquals("1.2 km", b.distanceLabel)
        assertEquals("A40", b.street)
        assertEquals(Maneuver.ROUNDABOUT, NextTurnParser.parse("At the roundabout, take the 2nd exit", "200 m", 0)!!.maneuver)
        assertNull(NextTurnParser.parse("Waze", "Drive safely", 0))
        assertNull(NextTurnParser.parse(null, null, 0))
    }
}
