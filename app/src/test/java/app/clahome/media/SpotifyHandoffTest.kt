package app.clahome.media

import app.clahome.core.HandoffStatus
import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.DeviceMatcher
import app.clahome.media.spotify.HandoffEngine
import app.clahome.media.spotify.Pkce
import app.clahome.media.spotify.PlayerState
import app.clahome.media.spotify.SpotifyApi
import app.clahome.media.spotify.SpotifyDevice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The handoff decision logic against a fake HTTP layer. */
class SpotifyHandoffTest {

    private val iphone = SpotifyDevice(id = "phone", name = "Bhavish's iPhone", type = "Smartphone", isActive = true)
    private val unit = SpotifyDevice(id = "unit", name = "8227L", type = "Smartphone")
    private val speaker = SpotifyDevice(id = "spk", name = "Kitchen", type = "Speaker")
    private val matcher = DeviceMatcher(model = "8227L")

    private class FakeApi(
        var player: ApiResult<PlayerState?>,
        var devices: MutableList<ApiResult<List<SpotifyDevice>>>,
        var transfer: ApiResult<Unit> = ApiResult.Ok(Unit),
    ) : SpotifyApi {
        val transferred = mutableListOf<String>()
        var deviceCalls = 0
        override suspend fun player() = player
        override suspend fun devices(): ApiResult<List<SpotifyDevice>> {
            deviceCalls++
            return if (devices.size > 1) devices.removeAt(0) else devices.first()
        }
        override suspend fun transfer(deviceId: String): ApiResult<Unit> {
            transferred += deviceId
            return transfer
        }
    }

    private suspend fun run(api: FakeApi, m: DeviceMatcher = matcher): Pair<HandoffStatus, Boolean> {
        var started = false
        val engine = HandoffEngine(api, nowMs = { 1_000L }, sleep = {}, deviceAttempts = 3)
        val status = engine.run(m, ensureAppRunning = { started = true }, onTransferred = {})
        return status to started
    }

    @Test
    fun transfersFromThePhoneToTheUnit() = runTest {
        val api = FakeApi(ApiResult.Ok(PlayerState(iphone, isPlaying = true)), mutableListOf(ApiResult.Ok(listOf(iphone, speaker, unit))))
        val (status, started) = run(api)
        assertEquals(HandoffStatus.Transferred("8227L", 1_000L), status)
        assertEquals(listOf("unit"), api.transferred)
        assertTrue(started)
    }

    @Test
    fun waitsForTheUnitToAppearInConnect() = runTest {
        val api = FakeApi(
            ApiResult.Ok(PlayerState(iphone, isPlaying = true)),
            mutableListOf(ApiResult.Ok(listOf(iphone)), ApiResult.Ok(listOf(iphone, unit))),
        )
        assertTrue(run(api).first is HandoffStatus.Transferred)
        assertEquals(2, api.deviceCalls)
    }

    @Test
    fun givesUpWhenTheUnitNeverAppears() = runTest {
        val api = FakeApi(ApiResult.Ok(PlayerState(iphone, isPlaying = true)), mutableListOf(ApiResult.Ok(listOf(iphone, speaker))))
        assertTrue(run(api).first is HandoffStatus.Skipped)
        assertEquals(3, api.deviceCalls)
        assertTrue(api.transferred.isEmpty())
    }

    @Test
    fun skipsWhenNothingPlaysOrAlreadyHere() = runTest {
        val nothing = FakeApi(ApiResult.Ok(null), mutableListOf(ApiResult.Ok(emptyList())))
        assertTrue(run(nothing).first is HandoffStatus.Skipped)
        val paused = FakeApi(ApiResult.Ok(PlayerState(iphone, isPlaying = false)), mutableListOf(ApiResult.Ok(emptyList())))
        val (s, started) = run(paused)
        assertTrue(s is HandoffStatus.Skipped)
        assertEquals(false, started)
        val here = FakeApi(ApiResult.Ok(PlayerState(unit.copy(isActive = true), isPlaying = true)), mutableListOf(ApiResult.Ok(emptyList())))
        assertTrue(run(here).first is HandoffStatus.Skipped)
        assertEquals(0, here.deviceCalls)
    }

    @Test
    fun backsOffOn429AndGivesUpQuietlyOn401And404() = runTest {
        val limited = FakeApi(ApiResult.Http(429, retryAfterSec = 12), mutableListOf(ApiResult.Ok(emptyList())))
        assertEquals(HandoffStatus.BackingOff(untilMs = 13_000L), run(limited).first)
        val defaultRetry = FakeApi(ApiResult.Http(429), mutableListOf(ApiResult.Ok(emptyList())))
        assertEquals(HandoffStatus.BackingOff(untilMs = 31_000L), run(defaultRetry).first)
        assertTrue(run(FakeApi(ApiResult.Http(401), mutableListOf(ApiResult.Ok(emptyList())))).first is HandoffStatus.Failed)
        val gone = FakeApi(
            ApiResult.Ok(PlayerState(iphone, isPlaying = true)),
            mutableListOf(ApiResult.Ok(listOf(unit))),
            transfer = ApiResult.Http(404),
        )
        assertTrue(run(gone).first is HandoffStatus.Failed)
        assertEquals(HandoffStatus.SignedOut, run(FakeApi(ApiResult.SignedOut, mutableListOf(ApiResult.Ok(emptyList())))).first)
    }

    @Test
    fun matcherPrefersRememberedIdThenModelThenHintAndNeverThePhone() {
        val renamed = SpotifyDevice(id = "unit", name = "CLA", type = "Automobile")
        assertEquals("unit", DeviceMatcher("8227L", rememberedId = "unit").pick(listOf(iphone, renamed), iphone)?.id)
        assertEquals("unit", DeviceMatcher("8227L").pick(listOf(iphone, unit), iphone)?.id)
        assertEquals("unit", DeviceMatcher("x", nameHint = "cla").pick(listOf(iphone, renamed), iphone)?.id)
        val android = SpotifyDevice(id = "a", name = "Android", type = "Smartphone")
        assertEquals("a", DeviceMatcher("x").pick(listOf(iphone, android), iphone)?.id)
        assertNull(DeviceMatcher("Bhavish's iPhone").pick(listOf(iphone), iphone))
        assertNull(DeviceMatcher("x").pick(listOf(iphone, speaker), iphone))
    }

    @Test
    fun pkceChallengeIsUnpaddedBase64UrlSha256() {
        // Expected value computed independently (Python hashlib + urlsafe_b64encode, '=' stripped).
        assertEquals("ngF5GsXcbwljx6u133FFr3Xht9xooA_DuaX_3QwODtc", Pkce.challenge("dBjftJeZ4CVP-mJ92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        val v = Pkce.newVerifier()
        assertEquals(64, v.length)
        assertTrue(v.all { it.isLetterOrDigit() || it in "-._~" })
    }
}
