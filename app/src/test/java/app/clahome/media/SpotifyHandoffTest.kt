package app.clahome.media

import app.clahome.core.HandoffStatus
import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.DeviceMatcher
import app.clahome.media.spotify.HandoffEngine
import app.clahome.media.spotify.HandoffOutcome
import app.clahome.media.spotify.MatchKind
import app.clahome.media.spotify.Pkce
import app.clahome.media.spotify.PlayerState
import app.clahome.media.spotify.SpotifyApi
import app.clahome.media.spotify.SpotifyDevice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The handoff decision table (REQUIREMENTS D4) against a fake Web API. Every row asserts whether a transfer was
 * attempted: a transfer happens only when the phone is really playing and this unit is identified, and every
 * failure leaves playback alone (no transfer call at all).
 */
class SpotifyHandoffTest {

    private val iphone = SpotifyDevice(id = "phone", name = "Bhavish's iPhone", type = "Smartphone", isActive = true)
    private val unit = SpotifyDevice(id = "unit", name = "CLA Home", type = "Tablet")
    private val speaker = SpotifyDevice(id = "spk", name = "Kitchen", type = "Speaker")
    private val laptop = SpotifyDevice(id = "mac", name = "MacBook", type = "Computer", isActive = true)
    private val matcher = DeviceMatcher(localNames = listOf("CLA Home", "8227L"))

    private val playingOnPhone = ApiResult.Ok(PlayerState(iphone, isPlaying = true))

    /** Scripted API: each call takes the next scripted answer (the last one repeats). */
    private class FakeApi(
        players: List<ApiResult<PlayerState?>>,
        devices: List<ApiResult<List<SpotifyDevice>>>,
        val transferResult: ApiResult<Unit> = ApiResult.Ok(Unit),
    ) : SpotifyApi {
        private val players = ArrayDeque(players)
        private val devices = ArrayDeque(devices)
        val transferred = mutableListOf<String>()
        var playerCalls = 0
        var deviceCalls = 0

        override suspend fun player(): ApiResult<PlayerState?> {
            playerCalls++
            return if (players.size > 1) players.removeFirst() else players.first()
        }

        override suspend fun devices(): ApiResult<List<SpotifyDevice>> {
            deviceCalls++
            return if (devices.size > 1) devices.removeFirst() else devices.first()
        }

        override suspend fun transfer(deviceId: String): ApiResult<Unit> {
            transferred += deviceId
            return transferResult
        }
    }

    private class Run(val outcome: HandoffOutcome, val startedApp: Boolean)

    private suspend fun run(api: FakeApi, m: DeviceMatcher = matcher, appStarts: Boolean = true): Run {
        var started = false
        val engine = HandoffEngine(api, nowMs = { 1_000L }, sleep = {}, deviceAttempts = 3)
        val outcome = engine.run(m) {
            started = true
            appStarts
        }
        return Run(outcome, started)
    }

    private fun devices(vararg d: SpotifyDevice): ApiResult<List<SpotifyDevice>> = ApiResult.Ok(d.toList())

    private fun skipped(why: String) = HandoffStatus.Skipped(why, 1_000L)

    // --- Happy paths ---

    @Test
    fun movesThePhonesPlaybackToTheUnitWhenItIsAlreadyListed() = runTest {
        val api = FakeApi(listOf(playingOnPhone), listOf(devices(iphone, speaker, unit)))
        val r = run(api)
        assertEquals(HandoffStatus.Transferred("CLA Home", 1_000L), r.outcome.status)
        assertEquals(listOf("unit"), api.transferred)
        assertEquals(MatchKind.NAME, r.outcome.match?.kind)
        assertFalse("Spotify already runs here: no need to start it", r.startedApp)
        assertEquals("checked twice: before and right before the transfer", 2, api.playerCalls)
    }

    @Test
    fun startsSpotifyHereAndWaitsForTheUnitToAppear() = runTest {
        val api = FakeApi(listOf(playingOnPhone), listOf(devices(iphone), devices(iphone), devices(iphone, unit)))
        val r = run(api)
        assertTrue(r.outcome.status is HandoffStatus.Transferred)
        assertTrue(r.startedApp)
        assertEquals(3, api.deviceCalls)
        assertEquals(listOf("unit"), api.transferred)
    }

    @Test
    fun anUnnamedDeviceThatAppearsAfterStartingSpotifyIsAWeakMatch() = runTest {
        val renamed = SpotifyDevice(id = "u2", name = "MTK Car", type = "Smartphone")
        val api = FakeApi(listOf(playingOnPhone), listOf(devices(iphone, speaker), devices(iphone, speaker, renamed)))
        val r = run(api)
        assertEquals(listOf("u2"), api.transferred)
        assertEquals(MatchKind.APPEARED, r.outcome.match?.kind)
        assertFalse("weak matches are only remembered after confirmation", r.outcome.match!!.kind.strong)
    }

    // --- Skips: nothing is moved ---

    @Test
    fun skipsWhenNothingIsPlayingAnywhere() = runTest {
        val api = FakeApi(listOf(ApiResult.Ok(null)), listOf(devices()))
        val r = run(api)
        assertEquals(skipped(HandoffEngine.WHY_NOTHING_PLAYING), r.outcome.status)
        assertTrue(api.transferred.isEmpty())
        assertEquals(0, api.deviceCalls)
        assertFalse(r.startedApp)
    }

    @Test
    fun skipsWhenThePhoneIsPaused() = runTest {
        val api = FakeApi(listOf(ApiResult.Ok(PlayerState(iphone, isPlaying = false))), listOf(devices(iphone, unit)))
        assertEquals(skipped(HandoffEngine.WHY_NOTHING_PLAYING), run(api).outcome.status)
        assertTrue(api.transferred.isEmpty())
    }

    @Test
    fun skipsWhenAlreadyPlayingHere() = runTest {
        val api = FakeApi(listOf(ApiResult.Ok(PlayerState(unit.copy(isActive = true), isPlaying = true))), listOf(devices(unit)))
        assertEquals(skipped(HandoffEngine.WHY_ALREADY_HERE), run(api).outcome.status)
        assertTrue(api.transferred.isEmpty())
        assertEquals(0, api.deviceCalls)
    }

    @Test
    fun neverStealsPlaybackFromASpeakerOrComputer() = runTest {
        for (other in listOf(speaker.copy(isActive = true), laptop, SpotifyDevice(id = "ipad", name = "iPad", type = "Tablet", isActive = true))) {
            val api = FakeApi(listOf(ApiResult.Ok(PlayerState(other, isPlaying = true))), listOf(devices(other, unit)))
            assertEquals(other.name, skipped(HandoffEngine.WHY_NOT_PHONE), run(api).outcome.status)
            assertTrue(api.transferred.isEmpty())
        }
    }

    @Test
    fun skipsWhenTheUnitNeverShowsUpInConnect() = runTest {
        val api = FakeApi(listOf(playingOnPhone), listOf(devices(iphone, speaker)))
        val r = run(api, appStarts = false)
        assertEquals(skipped(HandoffEngine.WHY_NOT_VISIBLE), r.outcome.status)
        assertEquals("one listing before starting Spotify, then three attempts", 4, api.deviceCalls)
        assertTrue(api.transferred.isEmpty())
    }

    @Test
    fun ambiguousCandidatesNeverPick() = runTest {
        val a = SpotifyDevice(id = "a", name = "Android", type = "Smartphone")
        val b = SpotifyDevice(id = "b", name = "Android", type = "Tablet")
        val api = FakeApi(listOf(playingOnPhone), listOf(devices(iphone, a, b)))
        assertEquals(skipped(HandoffEngine.WHY_NOT_VISIBLE), run(api, DeviceMatcher(listOf("x")), appStarts = false).outcome.status)
        assertTrue(api.transferred.isEmpty())
    }

    @Test
    fun recheckSkipsWhenThePhoneStoppedMeanwhile() = runTest {
        val paused = ApiResult.Ok(PlayerState(iphone, isPlaying = false))
        val api = FakeApi(listOf(playingOnPhone, paused), listOf(devices(iphone, unit)))
        assertEquals(skipped(HandoffEngine.WHY_STOPPED), run(api).outcome.status)
        assertTrue(api.transferred.isEmpty())
    }

    @Test
    fun recheckSkipsWhenSomeoneMovedPlaybackMeanwhile() = runTest {
        val onLaptop = ApiResult.Ok(PlayerState(laptop, isPlaying = true))
        val api = FakeApi(listOf(playingOnPhone, onLaptop), listOf(devices(iphone, unit)))
        assertEquals(skipped(HandoffEngine.WHY_MOVED), run(api).outcome.status)
        val here = ApiResult.Ok(PlayerState(unit, isPlaying = true))
        val api2 = FakeApi(listOf(playingOnPhone, here), listOf(devices(iphone, unit)))
        assertEquals(skipped(HandoffEngine.WHY_ALREADY_HERE), run(api2).outcome.status)
        assertTrue(api.transferred.isEmpty() && api2.transferred.isEmpty())
    }

    // --- Failures: quiet, never a transfer, retryable only when it can help ---

    @Test
    fun rateLimitBacksOffUntilRetryAfter() = runTest {
        val limited = FakeApi(listOf(ApiResult.Http(429, retryAfterSec = 12)), listOf(devices()))
        assertEquals(HandoffOutcome(HandoffStatus.BackingOff(untilMs = 13_000L), retryable = true), run(limited).outcome)
        val defaultRetry = FakeApi(listOf(ApiResult.Http(429)), listOf(devices()))
        assertEquals(HandoffStatus.BackingOff(untilMs = 31_000L), run(defaultRetry).outcome.status)
        val duringPolling = FakeApi(listOf(playingOnPhone), listOf(devices(iphone), ApiResult.Http(429, 5)))
        val r = run(duringPolling)
        assertTrue(r.outcome.status is HandoffStatus.BackingOff)
        assertTrue(duringPolling.transferred.isEmpty())
    }

    @Test
    fun authAndMissingDeviceErrorsGiveUpQuietly() = runTest {
        for (code in listOf(401, 403, 404)) {
            val api = FakeApi(listOf(ApiResult.Http(code)), listOf(devices()))
            val r = run(api).outcome
            assertTrue("$code", r.status is HandoffStatus.Failed)
            assertFalse("$code is not worth retrying", r.retryable)
            assertTrue(api.transferred.isEmpty())
        }
    }

    @Test
    fun aFailedTransferIsReportedAndNeverRetriedInTheSameRun() = runTest {
        val api = FakeApi(listOf(playingOnPhone), listOf(devices(iphone, unit)), transferResult = ApiResult.Http(404))
        val r = run(api).outcome
        assertTrue(r.status is HandoffStatus.Failed)
        assertEquals(listOf("unit"), api.transferred)
        val flaky = FakeApi(listOf(playingOnPhone), listOf(devices(iphone, unit)), transferResult = ApiResult.Http(502))
        val r2 = run(flaky).outcome
        assertTrue(r2.status is HandoffStatus.Failed && r2.retryable)
        assertEquals("one PUT only", 1, flaky.transferred.size)
    }

    @Test
    fun offlineAndServerErrorsAreRetryable() = runTest {
        val offline = run(FakeApi(listOf(ApiResult.Network("UnknownHostException")), listOf(devices()))).outcome
        assertEquals(HandoffStatus.Failed("Offline", 1_000L), offline.status)
        assertTrue(offline.retryable)
        assertTrue(run(FakeApi(listOf(ApiResult.Http(503)), listOf(devices()))).outcome.retryable)
    }

    @Test
    fun signedOutIsReportedAsSuch() = runTest {
        assertEquals(HandoffStatus.SignedOut, run(FakeApi(listOf(ApiResult.SignedOut), listOf(devices()))).outcome.status)
    }

    // --- Device matching ---

    @Test
    fun matcherFindsTheCarsOwnSpotifyByLocalNameIdOrHint() {
        val renamed = SpotifyDevice(id = "unit", name = "Mercedes CLA", type = "Automobile")
        assertEquals(MatchKind.PINNED, DeviceMatcher(listOf("x"), pinnedId = "unit").pick(listOf(iphone, renamed), iphone)?.kind)
        assertEquals(MatchKind.REMEMBERED, DeviceMatcher(listOf("x"), rememberedId = "unit").pick(listOf(iphone, renamed), iphone)?.kind)
        assertEquals("unit", DeviceMatcher(listOf(" cla home ")).pick(listOf(iphone, unit), iphone)?.device?.id)
        assertEquals(MatchKind.HINT, DeviceMatcher(listOf("x"), nameHint = "CLA").pick(listOf(iphone, renamed), iphone)?.kind)
        val android = SpotifyDevice(id = "a", name = "Android", type = "Smartphone")
        assertEquals(MatchKind.ANDROID_NAME, DeviceMatcher(listOf("x")).pick(listOf(iphone, android), iphone)?.kind)
    }

    @Test
    fun matcherNeverPicksThePhoneOrAnAppleDeviceOrARestrictedOne() {
        assertNull(DeviceMatcher(listOf("Bhavish's iPhone")).pick(listOf(iphone), iphone))
        assertNull(DeviceMatcher(listOf("x")).pick(listOf(iphone, speaker), iphone))
        val newIpad = SpotifyDevice(id = "ipad", name = "iPad", type = "Tablet")
        assertNull(DeviceMatcher(listOf("x")).pick(listOf(iphone, newIpad), iphone, seenBefore = setOf("phone")))
        val restricted = unit.copy(isRestricted = true)
        assertNull(matcher.pick(listOf(iphone, restricted), iphone))
    }

    @Test
    fun aPinnedDeviceIsExclusive() {
        val m = DeviceMatcher(listOf("CLA Home"), pinnedId = "other")
        assertNull("pinned but offline: no guessing", m.pick(listOf(iphone, unit), iphone))
        assertFalse(m.isThisUnit(unit))
        assertTrue(m.isThisUnit(SpotifyDevice(id = "other", name = "whatever")))
    }

    @Test
    fun onlyASmartphoneThatIsntTheUnitCountsAsThePhone() {
        assertTrue(matcher.isPhone(iphone))
        assertFalse(matcher.isPhone(speaker))
        assertFalse(matcher.isPhone(laptop))
        assertFalse(matcher.isPhone(SpotifyDevice(id = "unit", name = "CLA Home", type = "Smartphone")))
        assertFalse(matcher.isPhone(null))
    }

    @Test
    fun pkceChallengeIsUnpaddedBase64UrlSha256() {
        // Expected value computed independently (Python hashlib.sha256 + urlsafe_b64encode, '=' stripped).
        assertEquals("ngF5GsXcbwljx6u133FFr3Xht9xooA_DuaX_3QwODtc", Pkce.challenge("dBjftJeZ4CVP-mJ92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        val v = Pkce.newVerifier()
        assertEquals(64, v.length)
        assertTrue(v.all { it.isLetterOrDigit() || it in "-._~" })
        assertTrue("verifiers are random", Pkce.newVerifier() != v)
    }
}
