package app.clahome.media

import app.clahome.core.MediaState
import app.clahome.core.Packages

/**
 * When to show "Continued from iPhone" (REQUIREMENTS A7, DESIGN "Music card"): for [windowMs] starting when the
 * car's own Spotify session actually starts playing after a handoff, not when the Web API call returned (the
 * local session typically appears a second or two later, and the notice must not expire before it does).
 * If Spotify doesn't start playing here within [graceMs] of the transfer, nothing is shown.
 *
 * Not thread-safe; the repository calls it from one coroutine.
 */
class HandoffNotice(private val windowMs: Long = 4_000L, private val graceMs: Long = 30_000L) {
    private var transferAtMs: Long? = null
    private var shownFromMs: Long? = null

    /** A handoff completed at [atMs] (HandoffStatus.Transferred.atMs). Repeated calls for the same handoff are no-ops. */
    fun onTransferred(atMs: Long) {
        if (transferAtMs == atMs) return
        transferAtMs = atMs
        shownFromMs = null
    }

    /** The `handoffNoticeUntilMs` for [media] at [nowMs] (0 = no notice). */
    fun untilMs(media: MediaState?, nowMs: Long): Long {
        val at = transferAtMs ?: return 0L
        shownFromMs?.let { from ->
            return if (media?.appPackage == Packages.SPOTIFY) from + windowMs else 0L
        }
        if (nowMs - at > graceMs) {
            transferAtMs = null
            return 0L
        }
        if (media?.appPackage == Packages.SPOTIFY && media.isPlaying) {
            shownFromMs = nowMs
            return nowMs + windowMs
        }
        return 0L
    }
}
