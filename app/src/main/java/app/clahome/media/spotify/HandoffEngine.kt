package app.clahome.media.spotify

import app.clahome.core.HandoffStatus

/** How a Connect device was recognised as this head unit; the first three are strong (safe to remember). */
enum class MatchKind(val strong: Boolean) {
    PINNED(true),
    REMEMBERED(true),
    NAME(true),
    HINT(true),

    /** The only unit-type device that came online right after we started Spotify here. */
    APPEARED(false),

    /** The only unit-type device whose name contains "Android". */
    ANDROID_NAME(false),
}

data class DeviceMatch(val device: SpotifyDevice, val kind: MatchKind)

/**
 * Which Spotify Connect device is this head unit, and which one is the owner's phone.
 *
 * The unit is recognised, in order, by: the device id the owner pinned (exclusive: nothing else is guessed
 * then), the id remembered after a confirmed handoff, an exact name match against [localNames] (Spotify for
 * Android names itself after the system device name, else `Build.MODEL`), the owner's [nameHint] (substring),
 * then two weak heuristics that only apply when exactly one device qualifies: the unit-type device that
 * appeared after Spotify was started here, and a unit-type device named "Android". Ambiguity never picks.
 *
 * The phone (the only source we move playback from) is a "Smartphone" that isn't this unit.
 */
data class DeviceMatcher(
    val localNames: List<String>,
    val nameHint: String? = null,
    val pinnedId: String? = null,
    val rememberedId: String? = null,
) {
    private val names = localNames.map { it.trim() }.filter { it.isNotEmpty() }
    private val hint = nameHint?.trim()?.takeIf { it.length >= MIN_HINT_LENGTH }

    fun isThisUnit(device: SpotifyDevice?): Boolean {
        val d = device ?: return false
        if (pinnedId != null) return d.id == pinnedId
        if (rememberedId != null && d.id == rememberedId) return true
        return nameMatches(d) || hintMatches(d)
    }

    /** The owner's phone: a smartphone that isn't this unit. Tablets, speakers, computers, TVs never count. */
    fun isPhone(device: SpotifyDevice?): Boolean =
        device != null && !isThisUnit(device) && device.type.equals(TYPE_SMARTPHONE, ignoreCase = true)

    /**
     * Picks this unit among [devices], never the [phone]. [seenBefore] holds the device ids listed before
     * Spotify was started on the unit (null if we didn't start it), for the "appeared" heuristic.
     */
    fun pick(devices: List<SpotifyDevice>, phone: SpotifyDevice?, seenBefore: Set<String>? = null): DeviceMatch? {
        val candidates = devices.filter { d ->
            d.id != null && !d.isRestricted && d.id != phone?.id
        }
        if (pinnedId != null) {
            return candidates.firstOrNull { it.id == pinnedId }?.let { DeviceMatch(it, MatchKind.PINNED) }
        }
        if (rememberedId != null) {
            candidates.firstOrNull { it.id == rememberedId }?.let { return DeviceMatch(it, MatchKind.REMEMBERED) }
        }
        candidates.filter(::nameMatches).singleOrNull()?.let { return DeviceMatch(it, MatchKind.NAME) }
        candidates.filter(::hintMatches).singleOrNull()?.let { return DeviceMatch(it, MatchKind.HINT) }
        val unitTyped = candidates.filter { it.type in UNIT_TYPES && !it.looksLikeAppleDevice() }
        if (seenBefore != null) {
            unitTyped.filter { it.id !in seenBefore }.singleOrNull()?.let { return DeviceMatch(it, MatchKind.APPEARED) }
        }
        unitTyped.filter { it.name.contains("Android", ignoreCase = true) }.singleOrNull()
            ?.let { return DeviceMatch(it, MatchKind.ANDROID_NAME) }
        return null
    }

    private fun nameMatches(d: SpotifyDevice) = names.any { d.name.trim().equals(it, ignoreCase = true) }

    private fun hintMatches(d: SpotifyDevice) = hint != null && d.name.contains(hint, ignoreCase = true)

    private fun SpotifyDevice.looksLikeAppleDevice() =
        name.contains("iPhone", ignoreCase = true) || name.contains("iPad", ignoreCase = true)

    companion object {
        const val TYPE_SMARTPHONE = "Smartphone"
        val UNIT_TYPES = setOf("Automobile", "Smartphone", "Tablet")
        private const val MIN_HINT_LENGTH = 2
    }
}

/** One handoff run's outcome: the status to show, whether retrying later can help, and what was moved. */
data class HandoffOutcome(
    val status: HandoffStatus,
    val retryable: Boolean = false,
    val match: DeviceMatch? = null,
)

/**
 * The handoff decision (docs/SPEC.md section 5, REQUIREMENTS D4), separated from Android and HTTP so the whole
 * decision table is unit-tested with a fake [SpotifyApi]:
 *
 * 1. `GET /me/player`. Continue only if something is playing, not here, and on the owner's phone.
 * 2. `GET /me/player/devices`. If this unit isn't listed, start Spotify here ([ensureAppRunning]) and list
 *    again a few times while it registers with Connect.
 * 3. `GET /me/player` again right before moving: the phone must still be the one playing.
 * 4. `PUT /me/player {device_ids:[unit], play:true}`: Spotify continues the same song at the same position here
 *    and the phone goes quiet.
 *
 * Every failure stops before the transfer, and the transfer itself is never retried, so a failed run leaves
 * playback exactly where it was. 429 backs off (Retry-After); 401/403/404 give up quietly; 5xx and network
 * errors are reported as retryable for [HandoffScheduler].
 */
class HandoffEngine(
    private val api: SpotifyApi,
    private val nowMs: () -> Long,
    private val sleep: suspend (Long) -> Unit,
    private val deviceAttempts: Int = 4,
    private val attemptDelayMs: Long = 2_500L,
) {
    /** [ensureAppRunning] returns true if it had to start Spotify (so a newly listed device is meaningful). */
    suspend fun run(matcher: DeviceMatcher, ensureAppRunning: suspend () -> Boolean): HandoffOutcome {
        val player = when (val r = api.player()) {
            is ApiResult.Ok -> r.value
            else -> return failure(r)
        }
        if (player == null || !player.isPlaying) return skipped(WHY_NOTHING_PLAYING)
        if (matcher.isThisUnit(player.device)) return skipped(WHY_ALREADY_HERE)
        if (!matcher.isPhone(player.device)) return skipped(WHY_NOT_PHONE)
        val phone = player.device

        val before = when (val r = api.devices()) {
            is ApiResult.Ok -> r.value
            else -> return failure(r)
        }
        var match = matcher.pick(before, phone)
        if (match == null) {
            val started = ensureAppRunning()
            val seenBefore = if (started) before.mapNotNull { it.id }.toSet() else null
            for (attempt in 0 until deviceAttempts) {
                if (attempt > 0) sleep(attemptDelayMs)
                val devices = when (val r = api.devices()) {
                    is ApiResult.Ok -> r.value
                    else -> return failure(r)
                }
                match = matcher.pick(devices, phone, seenBefore)
                if (match != null) break
            }
        }
        if (match == null) return skipped(WHY_NOT_VISIBLE)

        // The phone may have paused, or someone may have picked another device, while we were waiting.
        val now = when (val r = api.player()) {
            is ApiResult.Ok -> r.value
            else -> return failure(r)
        }
        if (now == null || !now.isPlaying) return skipped(WHY_STOPPED)
        if (matcher.isThisUnit(now.device) || now.device?.id == match.device.id) return skipped(WHY_ALREADY_HERE)
        if (now.device?.id != phone?.id || !matcher.isPhone(now.device)) return skipped(WHY_MOVED)

        return when (val t = api.transfer(match.device.id!!)) {
            is ApiResult.Ok -> HandoffOutcome(HandoffStatus.Transferred(match.device.name, nowMs()), match = match)
            else -> failure(t)
        }
    }

    private fun skipped(why: String) = HandoffOutcome(HandoffStatus.Skipped(why, nowMs()))

    private fun failure(r: ApiResult<*>): HandoffOutcome = when (r) {
        is ApiResult.Http -> when {
            r.code == 429 -> HandoffOutcome(
                HandoffStatus.BackingOff(nowMs() + (r.retryAfterSec ?: DEFAULT_RETRY_AFTER_SEC).coerceIn(1, MAX_RETRY_AFTER_SEC) * 1000),
                retryable = true,
            )
            r.code == 401 -> HandoffOutcome(HandoffStatus.Failed("Spotify sign-in expired", nowMs()))
            r.code == 403 -> HandoffOutcome(HandoffStatus.Failed("Spotify refused the transfer (Premium needed)", nowMs()))
            r.code == 404 -> HandoffOutcome(HandoffStatus.Failed("Spotify couldn't reach the car's player", nowMs()))
            r.code >= 500 -> HandoffOutcome(HandoffStatus.Failed("Spotify error ${r.code}", nowMs()), retryable = true)
            else -> HandoffOutcome(HandoffStatus.Failed("Spotify error ${r.code}", nowMs()))
        }
        is ApiResult.Network -> HandoffOutcome(HandoffStatus.Failed("Offline", nowMs()), retryable = true)
        ApiResult.SignedOut -> HandoffOutcome(HandoffStatus.SignedOut)
        is ApiResult.Ok -> HandoffOutcome(HandoffStatus.Failed("Unexpected response", nowMs()))
    }

    companion object {
        const val WHY_NOTHING_PLAYING = "Nothing playing on the phone"
        const val WHY_ALREADY_HERE = "Already playing here"
        const val WHY_NOT_PHONE = "Spotify is playing on another device, not the phone"
        const val WHY_NOT_VISIBLE = "This car isn't visible in Spotify Connect"
        const val WHY_STOPPED = "The phone stopped playing"
        const val WHY_MOVED = "Playback moved to another device"
        private const val DEFAULT_RETRY_AFTER_SEC = 30L
        private const val MAX_RETRY_AFTER_SEC = 3_600L
    }
}
