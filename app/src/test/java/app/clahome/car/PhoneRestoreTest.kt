package app.clahome.car

import app.clahome.car.decode.CallTracker
import app.clahome.car.logcat.LineSource
import app.clahome.core.Clock
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The stock BT module logs its connect lines only when the phone connects, so after our own restart the seed usually
 * lacks them: the saved phone is restored while trusted (PhoneStore), and live music/call lines count as evidence.
 * Fictional names only.
 */
class PhoneRestoreTest {

    private class FakeStore(var saved: SavedPhone? = null) : PhoneStore {
        val writes = mutableListOf<SavedPhone>()
        var clears = 0

        override fun load(): SavedPhone? = saved

        override fun save(saved: SavedPhone) {
            writes += saved
            this.saved = saved
        }

        override fun clear() {
            clears++
            saved = null
        }
    }

    private var now = NOW

    private fun TestScope.pipeline(store: PhoneStore, boot: String = BOOT) = CarLogPipeline(
        scope = backgroundScope,
        dispatcher = StandardTestDispatcher(testScheduler),
        clock = Clock { now },
        source = LineSource { emptyFlow() },
        wallClock = { 0L },
        phoneStore = store,
        bootId = { boot },
    )

    private fun bt(body: String) = "11-23 10:00:00.000 D/${CarLogPipeline.TAG_BT}( 2099): tag-bt2$body"

    private val standby = "11-23 10:00:00.000 D/com.touchus.benchilauncher.MainService( 2099): listenlogread<<<onEnterStandbyMode"

    @Test
    fun restartWithNoConnectLineInTheSeedRestoresTheSavedPhone() = runTest {
        val store = FakeStore(SavedPhone("Test Phone", BOOT, confirmedAtMs = NOW - 30 * 60_000L))
        val p = pipeline(store)
        // The seed holds only unrelated BT lines (the connect lines were wiped from the ring).
        p.process(bt(" bluetoothprot recv::0d0a4f4b0d0a"), live = false, nowMs = NOW)
        p.onSeedDone()
        assertEquals("Test Phone", p.connectedPhone.value)
        assertEquals(0, store.clears)
        // A live music line confirms it: same name, the confirmation time moves on.
        now = NOW + PhoneStore.REFRESH_MS
        p.process(bt("MU: 3"), live = true, nowMs = now)
        assertEquals("Test Phone", p.connectedPhone.value)
        assertEquals(SavedPhone("Test Phone", BOOT, now), store.saved)
    }

    @Test
    fun theSavedPhoneShowsEvenWithNoLineAtAll() = runTest {
        val store = FakeStore(SavedPhone("Test Phone", BOOT, confirmedAtMs = NOW - 60_000L))
        val p = pipeline(store)
        p.onSeedDone()
        assertEquals("Test Phone", p.connectedPhone.value)
    }

    @Test
    fun aDisconnectLineInTheSeedOrLiveClearsIt() = runTest {
        val seeded = FakeStore(SavedPhone("Test Phone", BOOT, NOW - 60_000L))
        val p = pipeline(seeded)
        p.process(bt("IA: HFP断开"), live = false, nowMs = NOW)
        assertNull(p.connectedPhone.value)
        assertNull(seeded.saved)

        val live = FakeStore(SavedPhone("Test Phone", BOOT, NOW - 60_000L))
        val q = pipeline(live)
        q.onSeedDone()
        assertEquals("Test Phone", q.connectedPhone.value)
        q.process(bt("MG: onPhoneStatus() UNCONNECT"), live = true, nowMs = NOW + 1_000L)
        assertNull(q.connectedPhone.value)
        assertNull(live.saved)
        assertEquals(1, live.clears)
    }

    @Test
    fun accStandbyClearsTheSavedPhone() = runTest {
        val store = FakeStore(SavedPhone("Test Phone", BOOT, NOW - 60_000L))
        val p = pipeline(store)
        p.process(standby, live = false, nowMs = NOW)
        assertNull("never restored after the restart that follows ACC off", store.saved)
    }

    @Test
    fun aLiveEvidenceLineShowsAndSavesTheConnection() = runTest {
        val store = FakeStore()
        val p = pipeline(store)
        // Replayed lines are never saved: they may predate a disconnect that was wiped.
        p.process(bt(" hexstring: MX0A1B2C3D4E5F6Test Phone"), live = false, nowMs = NOW)
        assertEquals("Test Phone", p.connectedPhone.value)
        assertTrue(store.writes.isEmpty())
        p.process(bt("MI: -+- Song A"), live = true, nowMs = NOW + 1_000L)
        assertEquals("Test Phone", p.connectedPhone.value)
        assertEquals(SavedPhone("Test Phone", BOOT, NOW + 1_000L), store.saved)
        // More music within the refresh interval: no write per line.
        p.process(bt("MB: 音乐播放中"), live = true, nowMs = NOW + 2_000L)
        assertEquals(1, store.writes.size)
    }

    @Test
    fun evidenceWithNoKnownNameShowsTheDefaultName() = runTest {
        val store = FakeStore()
        val p = pipeline(store)
        p.process(bt("MA: 音乐暂停中/连接成功"), live = true, nowMs = NOW)
        assertEquals(CallTracker.DEFAULT_PHONE_NAME, p.connectedPhone.value)
        assertEquals(CallTracker.DEFAULT_PHONE_NAME, store.saved?.name)
    }

    @Test
    fun aStaleSaveIsIgnoredAndDropped() = runTest {
        val otherBoot = FakeStore(SavedPhone("Test Phone", "boot-0", NOW - 60_000L))
        val p = pipeline(otherBoot)
        p.onSeedDone()
        assertNull(p.connectedPhone.value)
        assertNull(otherBoot.saved)

        val tooOld = FakeStore(SavedPhone("Test Phone", BOOT, NOW - PhoneStore.MAX_AGE_MS - 1))
        val q = pipeline(tooOld)
        q.onSeedDone()
        assertNull(q.connectedPhone.value)
        assertNull(tooOld.saved)

        // Saved "later" than now in elapsed time can only be another boot whose id we failed to tell apart.
        val future = FakeStore(SavedPhone("Test Phone", BOOT, NOW + 60_000L))
        val r = pipeline(future)
        r.onSeedDone()
        assertNull(r.connectedPhone.value)
    }

    @Test
    fun codecRoundTripsAndRejectsGarbage() {
        val s = SavedPhone("Test; Phone", "3f1c-boot", 123_456L)
        assertEquals(s, PhoneCodec.decode(PhoneCodec.encode(s)))
        assertNull(PhoneCodec.decode("garbage"))
        assertNull(PhoneCodec.decode("v1;boot;-5;Test Phone"))
        assertNull(PhoneCodec.decode("v1;boot;5; "))
        assertNull(PhoneCodec.decode(null))
    }

    private companion object {
        const val BOOT = "boot-1"
        const val NOW = 10 * 60 * 60_000L
    }
}
