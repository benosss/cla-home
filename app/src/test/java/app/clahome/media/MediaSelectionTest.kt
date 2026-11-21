package app.clahome.media

import android.media.session.PlaybackState
import app.clahome.core.MediaState
import app.clahome.core.Packages
import app.clahome.core.Samples
import app.clahome.media.bt.BtAudioState
import app.clahome.media.bt.BtAudioTracker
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

    /** One arbiter call: the session (track, playing, last played) against the Bluetooth module's state. */
    private fun arbiter(
        session: Boolean = false,
        sessionPlaying: Boolean = false,
        sessionAt: Long? = null,
        bt: BtAudioState = BtAudioState(),
    ) = SourceArbiter.choose(session, sessionPlaying, sessionAt, bt)

    private fun btPlaying(title: String? = null, at: Long = 20) =
        BtAudioState(connected = true, playing = true, title = title, artist = null, lastPlayingAtMs = at)

    private fun btPaused(title: String? = null, at: Long? = 20) =
        BtAudioState(connected = true, playing = false, title = title, lastPlayingAtMs = at)

    @Test
    fun aPlayingSessionWinsOverEverything() {
        assertEquals(MediaSourceKind.SESSION, arbiter(session = true, sessionPlaying = true, sessionAt = 10, bt = btPlaying("Song")))
        assertEquals(MediaSourceKind.SESSION, arbiter(session = true, sessionPlaying = true, sessionAt = 10, bt = btPlaying()))
        assertEquals(MediaSourceKind.SESSION, arbiter(session = true, sessionPlaying = true, sessionAt = 10))
    }

    @Test
    fun bluetoothPlayingWithATrackBeatsAPausedSession() {
        assertEquals(MediaSourceKind.BLUETOOTH, arbiter(session = true, sessionAt = 10, bt = btPlaying("Song")))
    }

    /** Seen on the car: iPhone playing over the phone Bluetooth (MB / MU3), no MI frame; Spotify paused on the unit. */
    @Test
    fun bluetoothPlayingWithoutTrackInfoBeatsAPausedSessionWithATrack() {
        assertEquals(MediaSourceKind.BLUETOOTH, arbiter(session = true, sessionAt = 10, bt = btPlaying(title = null)))
        assertEquals("even a session that played later", MediaSourceKind.BLUETOOTH, arbiter(session = true, sessionAt = 99, bt = btPlaying(at = 20)))
        assertEquals("no session at all", MediaSourceKind.BLUETOOTH, arbiter(bt = btPlaying()))
    }

    @Test
    fun bluetoothNotConnectedNeverShows() {
        val gone = BtAudioState(connected = false, playing = true, title = "Song", lastPlayingAtMs = 20)
        assertEquals(MediaSourceKind.SESSION, arbiter(session = true, sessionAt = 10, bt = gone))
        assertEquals(MediaSourceKind.NONE, arbiter(bt = gone))
        assertEquals(MediaSourceKind.NONE, arbiter(bt = BtAudioState(connected = false, lastPlayingAtMs = 5)))
    }

    @Test
    fun withNothingPlayingTheMostRecentSourceStays() {
        assertEquals(MediaSourceKind.BLUETOOTH, arbiter(session = true, sessionAt = 10, bt = btPaused("Song", at = 20)))
        assertEquals(MediaSourceKind.SESSION, arbiter(session = true, sessionAt = 30, bt = btPaused("Song", at = 20)))
        assertEquals("never played: the session wins the tie", MediaSourceKind.SESSION, arbiter(session = true, bt = btPaused("Song", at = null)))
        assertEquals(MediaSourceKind.BLUETOOTH, arbiter(bt = btPaused("Song", at = null)))
        assertEquals(MediaSourceKind.SESSION, arbiter(session = true, sessionAt = 5))
    }

    /** Pausing the iPhone from the card (no track info) keeps the card on Bluetooth, so play works again. */
    @Test
    fun bluetoothPausedWithoutTrackInfoStaysIfItPlayedLast() {
        assertEquals(MediaSourceKind.BLUETOOTH, arbiter(session = true, sessionAt = 10, bt = btPaused(title = null, at = 20)))
        assertEquals(MediaSourceKind.SESSION, arbiter(session = true, sessionAt = 30, bt = btPaused(title = null, at = 20)))
        assertEquals(MediaSourceKind.BLUETOOTH, arbiter(bt = btPaused(title = null, at = 20)))
    }

    /** Connected for calls only (never played, no track): no music card for it. */
    @Test
    fun bluetoothConnectedButNeverPlayedWithoutATrackDoesNotShow() {
        val idle = BtAudioState(connected = true)
        assertEquals(MediaSourceKind.NONE, arbiter(bt = idle))
        assertEquals(MediaSourceKind.SESSION, arbiter(session = true, bt = idle))
        assertEquals(MediaSourceKind.NONE, arbiter())
    }

    @Test
    fun theBluetoothCardWithoutTrackInfoNamesThePhoneAndTheState() {
        val playing = bluetoothMedia(btPlaying(title = null), nowMs = 100)
        assertEquals(Packages.BT_AUDIO, playing.appPackage)
        assertEquals("iPhone", playing.title)
        assertEquals("Bluetooth audio · Playing", playing.artist)
        assertEquals(true, playing.isPlaying)
        val paused = bluetoothMedia(btPaused(title = null), nowMs = 100)
        assertEquals("Bluetooth audio · Paused", paused.artist)
        assertEquals(false, paused.isPlaying)
    }

    @Test
    fun theBluetoothCardShowsTheTrackOnceTheModuleSendsIt() {
        val m = bluetoothMedia(BtAudioState(connected = true, playing = true, title = "Track", artist = "Artist", lastPlayingAtMs = 1), nowMs = 5)
        assertEquals("Track", m.title)
        assertEquals("Artist", m.artist)
        assertEquals(0L, m.durationMs)
        assertNull(m.art)
        val noArtist = bluetoothMedia(BtAudioState(connected = true, playing = true, title = "Track"), nowMs = 5)
        assertNull(noArtist.artist)
    }

    /** The exact car sequence through the tracker: MB, MU3 (no MI), then MI fills the card. */
    @Test
    fun theCarSequenceSwitchesTheCardToBluetoothAndFillsItLater() {
        val t = BtAudioTracker()
        t.apply("MB".toByteArray(), 1_000)
        t.apply("MU3".toByteArray(), 1_100)
        assertEquals(MediaSourceKind.BLUETOOTH, arbiter(session = true, sessionAt = 500, bt = t.state))
        assertEquals("iPhone", bluetoothMedia(t.state, 1_200).title)
        t.apply("MITrack\nArtist\n0\n1\n10".toByteArray(), 1_300)
        assertEquals("Track", bluetoothMedia(t.state, 1_400).title)
        t.apply("MA".toByteArray(), 2_000)
        assertEquals("paused, played last: stays", MediaSourceKind.BLUETOOTH, arbiter(session = true, sessionAt = 500, bt = t.state))
        t.apply("MY".toByteArray(), 3_000)
        assertEquals("disconnected: back to the session", MediaSourceKind.SESSION, arbiter(session = true, sessionAt = 500, bt = t.state))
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
