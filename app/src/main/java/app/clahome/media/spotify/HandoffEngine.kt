package app.clahome.media.spotify

import app.clahome.core.HandoffStatus

/**
 * Which Spotify Connect device is this head unit. Spotify on Android names itself after `Build.MODEL`;
 * [nameHint] (configurable) and the remembered device id cover units that rename themselves.
 */
data class DeviceMatcher(
    val model: String,
    val nameHint: String? = null,
    val rememberedId: String? = null,
) {
    fun isThisUnit(device: SpotifyDevice?): Boolean {
        if (device == null) return false
        if (rememberedId != null && device.id == rememberedId) return true
        if (device.name.equals(model, ignoreCase = true)) return true
        return !nameHint.isNullOrBlank() && device.name.contains(nameHint, ignoreCase = true)
    }

    /** The best candidate that isn't [playingOn] (the phone), or null. */
    fun pick(devices: List<SpotifyDevice>, playingOn: SpotifyDevice?): SpotifyDevice? {
        val candidates = devices.filter { it.id != null && !it.isRestricted && it.id != playingOn?.id }
        return candidates.firstOrNull { rememberedId != null && it.id == rememberedId }
            ?: candidates.firstOrNull { it.name.equals(model, ignoreCase = true) }
            ?: candidates.firstOrNull { !nameHint.isNullOrBlank() && it.name.contains(nameHint, ignoreCase = true) }
            ?: candidates.firstOrNull { it.type in UNIT_TYPES && it.name.contains("Android", ignoreCase = true) }
    }

    private companion object {
        val UNIT_TYPES = setOf("Automobile", "Smartphone", "Tablet")
    }
}

/**
 * The handoff decision (docs/SPEC.md section 5), separated from Android and HTTP so it can be tested
 * with a fake [SpotifyApi]:
 * 1. `GET /me/player`: nothing to do unless something plays on another device;
 * 2. make sure the Spotify app on the unit runs, so it shows up as a Connect device;
 * 3. `GET /me/player/devices` (a few times while the app registers), pick this unit;
 * 4. `PUT /me/player {device_ids, play: true}`.
 * 429 backs off (Retry-After), 401/404 and network errors give up quietly.
 */
class HandoffEngine(
    private val api: SpotifyApi,
    private val nowMs: () -> Long,
    private val sleep: suspend (Long) -> Unit,
    private val deviceAttempts: Int = 4,
    private val attemptDelayMs: Long = 2_500L,
) {
    /** [onTransferred] receives the device id to remember. */
    suspend fun run(
        matcher: DeviceMatcher,
        ensureAppRunning: suspend () -> Unit,
        onTransferred: (SpotifyDevice) -> Unit,
    ): HandoffStatus {
        val player = when (val r = api.player()) {
            is ApiResult.Ok -> r.value
            else -> return failure(r)
        }
        if (player == null || !player.isPlaying) return HandoffStatus.Skipped("Nothing playing on another device", nowMs())
        if (matcher.isThisUnit(player.device)) return HandoffStatus.Skipped("Already playing here", nowMs())

        ensureAppRunning()
        repeat(deviceAttempts) { attempt ->
            val devices = when (val r = api.devices()) {
                is ApiResult.Ok -> r.value
                else -> return failure(r)
            }
            val target = matcher.pick(devices, playingOn = player.device)
            if (target != null) {
                return when (val t = api.transfer(target.id!!)) {
                    is ApiResult.Ok -> {
                        onTransferred(target)
                        HandoffStatus.Transferred(target.name, nowMs())
                    }
                    else -> failure(t)
                }
            }
            if (attempt < deviceAttempts - 1) sleep(attemptDelayMs)
        }
        return HandoffStatus.Skipped("This unit is not visible in Spotify Connect", nowMs())
    }

    private fun failure(r: ApiResult<*>): HandoffStatus = when (r) {
        is ApiResult.Http -> when (r.code) {
            429 -> HandoffStatus.BackingOff(nowMs() + (r.retryAfterSec ?: DEFAULT_RETRY_AFTER_SEC) * 1000)
            401 -> HandoffStatus.Failed("Spotify sign-in expired", nowMs())
            404 -> HandoffStatus.Failed("No active Spotify device", nowMs())
            else -> HandoffStatus.Failed("Spotify error ${r.code}", nowMs())
        }
        is ApiResult.Network -> HandoffStatus.Failed("Offline", nowMs())
        ApiResult.SignedOut -> HandoffStatus.SignedOut
        is ApiResult.Ok -> HandoffStatus.Failed("Unexpected", nowMs())
    }

    private companion object {
        const val DEFAULT_RETRY_AFTER_SEC = 30L
    }
}
