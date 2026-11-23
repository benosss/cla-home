package app.clahome.car

import app.clahome.car.decode.CallTracker
import app.clahome.core.CallLogEntry.Direction
import app.clahome.core.CallState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallTrackerTest {

    private var wall = 1_000L
    private val t = CallTracker { wall }

    private fun bt(body: String, now: Long = 0, live: Boolean = true) = t.apply("tag-bt2$body", now, live)

    @Test
    fun connectionLinesFromTheCaptureKeepTheTrackerIdle() {
        val btLines = Fixtures.lines("raw-can-bt-session.log")
            .filter { "BluetoothProtocolAnalyzer2" in it }
            .map { it.substringAfter("): ") }
        btLines.forEach { t.apply(it, 0, live = true) }
        assertEquals(CallState.Idle, t.state)
        assertTrue(t.recent.isEmpty())
        // The capture ends with "MG: onPhoneStatus() UNCONNECT" (no phone connected).
        assertNull(t.connectedPhone)
    }

    @Test
    fun incomingAnsweredAndHungUp() {
        bt("PB: name=Alex Morgan number=+44 7700 900123", live = false)
        bt("MG: onPhoneStatus() CONNECTED")
        bt("ID: onIncomingCall() 07700900123", now = 10)
        assertEquals(CallState.Ringing("Alex Morgan", "07700900123"), t.state)
        bt("IG: 已接通-----------", now = 20)
        assertEquals(CallState.Active("Alex Morgan", "07700900123", sinceMs = 20), t.state)
        bt("IF: 挂机------------", now = 90)
        assertEquals(CallState.Idle, t.state)
        assertEquals(Direction.INCOMING, t.recent.single().direction)
        assertEquals("Alex Morgan", t.recent.single().name)
        assertEquals(1_000L, t.recent.single().atWallMs)
    }

    @Test
    fun missedAndOutgoingCallsAreLoggedNewestFirst() {
        bt("ID: onIncomingCall() 0123456789", now = 1)
        bt("MG: onPhoneStatus() CONNECTED", now = 2) // Caller gave up.
        wall = 2_000
        bt("IR: onPhoneCallingOut() 0987654321", now = 3)
        assertTrue(t.state is CallState.Dialing)
        bt("MG: onPhoneStatus() TALKING", now = 4)
        assertTrue(t.state is CallState.Active)
        bt("IF:", now = 5)
        assertEquals(listOf(Direction.OUTGOING, Direction.MISSED), t.recent.map { it.direction })
    }

    @Test
    fun replayedLinesNeverStartACall() {
        bt("ID: onIncomingCall() 0123456789", live = false)
        bt("MG: onPhoneStatus() INCOMING_CALL", live = false)
        assertEquals(CallState.Idle, t.state)
    }

    @Test
    fun connectedPhoneNameAndDisconnect() {
        bt(" hexstring: MX0A1B2C3D4E5F6Bhavish's iPhone")
        assertEquals("Bhavish's iPhone", t.connectedPhone)
        bt("IA: HFP断开")
        assertNull(t.connectedPhone)
    }

    @Test
    fun staleRingingExpires() {
        bt("MG: onPhoneStatus() INCOMING_CALL", now = 0)
        assertTrue(t.state is CallState.Ringing)
        assertEquals(false, t.expire(nowMs = 60_000))
        assertEquals(true, t.expire(nowMs = 200_000))
        assertEquals(CallState.Idle, t.state)
    }

    @Test
    fun callRecordLinesNameCallersToo() {
        bt("PD: name=Garage number=01632 960123", live = false)
        bt("PB: invalid protocol name=broken", live = false)
        bt("ID: onIncomingCall() +441632960123", now = 5)
        assertEquals(CallState.Ringing("Garage", "+441632960123"), t.state)
    }

    @Test
    fun hiddenNumberAndTheStatusOnlyPath() {
        // Some phones send only the status lines (MG digit -> EPhoneStatus as PhoneStatusProtocol.setPhoneStatus maps it).
        bt("MG: onPhoneStatus() INCOMING_CALL", now = 1)
        bt("ID: onIncomingCall() ", now = 2) // withheld number
        assertEquals(CallState.Ringing(null, null), t.state)
        bt("MG: onPhoneStatus() TALKING", now = 3)
        assertEquals(CallState.Active(null, null, sinceMs = 3), t.state)
        bt("MG: onPhoneStatus() CONNECTED", now = 4) // back to connected = call over
        assertEquals(CallState.Idle, t.state)
        assertEquals(Direction.INCOMING, t.recent.single().direction)
    }

    @Test
    fun unrelatedLinesAreIgnored() {
        assertEquals(false, t.apply("something else", 0, true))
        assertEquals(false, bt(" bluetoothprot recv::0d0a49560d0a"))
    }

    @Test
    fun liveMusicLinesShowAConnectedPhoneWithTheLastKnownName() {
        // A restart: the connect lines are gone, the seed only has music lines (replayed = not evidence).
        bt("MI: -+- Song A", live = false)
        bt("MU: 3", live = false)
        assertNull(t.connectedPhone)
        assertEquals(0, t.liveConfirmations)
        bt("MU: 3")
        assertEquals(CallTracker.DEFAULT_PHONE_NAME, t.connectedPhone)
        assertEquals(1, t.liveConfirmations)
        // The name from an earlier MX0 line wins for the next evidence after a disconnect.
        bt(" hexstring: MX0A1B2C3D4E5F6Test Phone")
        bt("IA: HFP断开")
        assertNull(t.connectedPhone)
        bt("MB: 音乐播放中")
        assertEquals("Test Phone", t.connectedPhone)
    }

    @Test
    fun disconnectedMusicLinesAreNotEvidence() {
        bt("MU: 1")
        bt("MY: A2DP断开")
        bt(" hexstring: MU1")
        bt(" hexstring: MI")
        assertNull(t.connectedPhone)
        assertEquals(0, t.liveConfirmations)
    }

    @Test
    fun liveCallLinesAreEvidenceToo() {
        bt("MG: onPhoneStatus() INCOMING_CALL", now = 1)
        assertEquals(CallTracker.DEFAULT_PHONE_NAME, t.connectedPhone)
        assertTrue(t.state is CallState.Ringing)
    }

    @Test
    fun aRestoredNameShowsUntilADisconnectLine() {
        t.restore("Test Phone")
        assertEquals("Test Phone", t.connectedPhone)
        bt("MG: onPhoneStatus() CONNECTED", live = false)
        assertEquals("Test Phone", t.connectedPhone)
        bt("MG: onPhoneStatus() UNCONNECT", live = false)
        assertNull(t.connectedPhone)
    }
}
