package app.clahome.core

import androidx.compose.runtime.Immutable

/**
 * The switch-on cover (design 4a "Clean" in the switch-on doc): a full-screen gauge drawn over every app from the
 * wake until Home is in front with Waze in its panel and the music back, so the stock launcher's media restore and
 * Waze's cold start are never seen. Times are on [AppEnvironment.clock]; a step's time is null until it is done.
 */
@Immutable
data class StartupCoverState(
    val startedAtMs: Long,
    val musicDoneAtMs: Long? = null,
    val navDoneAtMs: Long? = null,
    val homeDoneAtMs: Long? = null,
    /** Everything is done, or the cap ran out: the needle slams, and the cover lifts [CUT_MS] later. */
    val readyAtMs: Long? = null,
) {
    companion object {
        /** From ready to the cover gone: the slam, its flash and the cut to Home. */
        const val CUT_MS = 450L
    }
}
