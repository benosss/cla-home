package app.clahome.media

import android.media.session.PlaybackState
import app.clahome.core.MediaState
import app.clahome.core.Packages
import app.clahome.core.Samples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which source is "now playing" (D1/D5/B10) and when "Continued from iPhone" shows (A7). */
class MediaSelectionTest {

    private fun s(key: String, state: Int?, track: Boolean = true) = SessionSnapshot(key, state, track)

    @Test
    fun thePlayingSessionWins() {
        val sessions = listOf(s("yt", PlaybackState.STATE_PAUSED), s("spotify", PlaybackState.STATE_PLAYING))
        assertEquals("spotify", SessionPicker.pick(sessions, current = "yt"))
    }

    @Test
    fun aBufferingCurrentSessionKeepsTheCard() {
        // Track change on Spotify: it buffers while YT Music is (also) reported playing.
        val sessions = listOf(s("yt", PlaybackState.STATE_PLAYING), s("spotify", PlaybackState.STATE_BUFFERING))
        assertEquals("spotify", SessionPicker.pick(sessions, current = "spotify"))
        assertEquals("yt", SessionPicker.pick(sessions, current = null))
    }

    @Test
    fun aPausedCurrentSessionStaysUntilSomethingElsePlays() {
        val sessions = listOf(s("yt", PlaybackState.STATE_PAUSED), s("spotify", PlaybackState.STATE_PAUSED))
        assertEquals("spotify", SessionPicker.pick(sessions, current = "spotify"))
        assertEquals("most recent first when nothing is current", "yt", SessionPicker.pick(sessions, current = null))
    }

    @Test
    fun sessionsWithoutATrackNeverShow() {
        // e.g. the stock launcher's legacy media-button session: no metadata.
        val sessions = listOf(s("stock", PlaybackState.STATE_PLAYING, track = false), s("spotify", PlaybackState.STATE_STOPPED))
        assertEquals("spotify", SessionPicker.pick(sessions, current = null))
        assertNull(SessionPicker.pick(listOf(s("stock", null, track = false)), current = null))
        assertNull(SessionPicker.pick(emptyList<SessionSnapshot<String>>(), current = "gone"))
    }

    @Test
    fun whateverPlaysWinsBetweenSessionAndBluetooth() {
        assertEquals(MediaSourceKind.SESSION, SourceArbiter.choose(true, true, 10, true, true, 20))
        assertEquals(MediaSourceKind.BLUETOOTH, SourceArbiter.choose(true, false, 10, true, true, 20))
        assertEquals(MediaSourceKind.SESSION, SourceArbiter.choose(true, true, 10, false, false, null))
    }

    @Test
    fun withNothingPlayingTheMostRecentSourceStays() {
        assertEquals(MediaSourceKind.BLUETOOTH, SourceArbiter.choose(true, false, 10, true, false, 20))
        assertEquals(MediaSourceKind.SESSION, SourceArbiter.choose(true, false, 30, true, false, 20))
        assertEquals("never played: the session wins the tie", MediaSourceKind.SESSION, SourceArbiter.choose(true, false, null, true, false, null))
        assertEquals(MediaSourceKind.BLUETOOTH, SourceArbiter.choose(false, false, null, true, false, null))
        assertEquals(MediaSourceKind.NONE, SourceArbiter.choose(false, false, null, false, false, 5))
    }

    private val spotifyPlaying: MediaState = Samples.media.copy(appPackage = Packages.SPOTIFY, isPlaying = true)

    @Test
    fun theNoticeStartsWhenTheCarsSpotifyStartsPlaying() {
        val n = HandoffNotice(windowMs = 4_000, graceMs = 30_000)
        n.onTransferred(atMs = 1_000)
        assertEquals("the local session isn't up yet", 0L, n.untilMs(null, 1_500))
        assertEquals(0L, n.untilMs(spotifyPlaying.copy(isPlaying = false), 2_000))
        assertEquals(7_000L, n.untilMs(spotifyPlaying, 3_000))
        assertEquals("stable once started", 7_000L, n.untilMs(spotifyPlaying, 5_000))
        n.onTransferred(atMs = 1_000) // the same status again
        assertEquals(7_000L, n.untilMs(spotifyPlaying, 6_000))
    }

    @Test
    fun noNoticeForOtherAppsOrLateStarts() {
        val n = HandoffNotice(windowMs = 4_000, graceMs = 30_000)
        n.onTransferred(atMs = 0)
        assertEquals(0L, n.untilMs(spotifyPlaying.copy(appPackage = Packages.YT_MUSIC), 1_000))
        assertEquals("too late to be this handoff", 0L, n.untilMs(spotifyPlaying, 31_000))
        assertEquals(0L, n.untilMs(spotifyPlaying, 32_000))
        assertEquals("nothing transferred, nothing shown", 0L, HandoffNotice().untilMs(spotifyPlaying, 0))
    }

    @Test
    fun aNewHandoffRestartsTheNotice() {
        val n = HandoffNotice(windowMs = 4_000)
        n.onTransferred(0)
        assertEquals(5_000L, n.untilMs(spotifyPlaying, 1_000))
        n.onTransferred(600_000)
        assertEquals(605_000L, n.untilMs(spotifyPlaying, 601_000))
    }
}
