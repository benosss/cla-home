package app.clahome.media

import app.clahome.core.QueueItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Up next from a session queue, and the tap / open commands, against fake controllers and queues (D6). */
class UpNextTest {

    private fun e(id: Long, title: String?, subtitle: String? = "Artist", mediaId: String? = "m$id") =
        SessionQueueEntry(id, title, subtitle, mediaId)

    /** Spotify's shape on the car: "Play Queue", 50 entries, the playing one inside it with activeQueueItemId set. */
    private val spotify = (0L until 50L).map { e(1_000 + it, "Song $it") }

    // ---- Which entries are "next" ----

    @Test
    fun theEntriesAfterTheActiveQueueItemAreUpNext() {
        val next = UpNext.after(spotify, activeId = 1_010, current = null, max = 4)
        assertEquals(listOf("Song 11", "Song 12", "Song 13", "Song 14"), next.map { it.title })
        assertEquals(listOf(1_011L, 1_012L, 1_013L, 1_014L), next.map { it.id })
        assertEquals(listOf("Artist", "Artist", "Artist", "Artist"), next.map { it.subtitle })
    }

    @Test
    fun withoutAnActiveIdTheCurrentSongIsFoundByMediaIdThenByTitle() {
        // Apps that leave activeQueueItemId at UNKNOWN_ID used to show the top of the queue (already-played songs).
        val byMediaId = UpNext.after(spotify, QueueItem.NO_ID, CurrentTrack("Whatever", null, "m1020"), 2)
        assertEquals(listOf("Song 21", "Song 22"), byMediaId.map { it.title })

        val byTitle = UpNext.after(spotify, QueueItem.NO_ID, CurrentTrack("Song 30", "Artist", null), 2)
        assertEquals(listOf("Song 31", "Song 32"), byTitle.map { it.title })

        // A different artist with the same title is a different song.
        assertEquals(-1, UpNext.currentIndex(spotify, QueueItem.NO_ID, CurrentTrack("Song 30", "Someone else", null)))
    }

    @Test
    fun aStaleActiveIdFallsBackToTheSongOnTheCard() {
        // The playback state moved to a new id before the new queue arrived: the card's song still anchors the list.
        val next = UpNext.after(spotify, activeId = 9_999, current = CurrentTrack("Song 5", "Artist", "m1005"), max = 1)
        assertEquals(listOf("Song 6"), next.map { it.title })
    }

    @Test
    fun aQueueOfOnlyUpcomingSongsIsShownWhole() {
        // YT Music's "Up next" can hold only what's next: the playing song isn't in it.
        val yt = (0L until 25L).map { e(it, "Next $it") }
        val next = UpNext.after(yt, activeId = QueueItem.NO_ID, current = CurrentTrack("Now", "Artist", "now"), max = 4)
        assertEquals(listOf("Next 0", "Next 1", "Next 2", "Next 3"), next.map { it.title })
    }

    @Test
    fun theEndOfTheQueueAndUntitledEntriesShowNothing() {
        assertTrue(UpNext.after(spotify, activeId = 1_049, current = null, max = 4).isEmpty())
        assertTrue(UpNext.after(emptyList(), activeId = 1, current = null, max = 4).isEmpty())
        assertTrue(UpNext.after(spotify, activeId = 1_000, current = null, max = 0).isEmpty())
        val gaps = listOf(e(1, "Now"), e(2, null), e(3, " "), e(4, "After"))
        assertEquals(listOf(4L), UpNext.after(gaps, activeId = 1, current = null, max = 4).map { it.id })
    }

    // ---- What a tap plays ----

    @Test
    fun aTapPlaysTheSameQueueIdWhileItStillCarriesTheSameSong() {
        assertEquals(1_012L, UpNext.resolve(spotify, QueueItem("Song 12", "Artist", id = 1_012)))
    }

    @Test
    fun aRenumberedQueueIsMatchedByTitleNeverByAStaleId() {
        // The app rebuilt its queue: id 1_012 now holds another song. The tap must play "Song 12", wherever it went.
        val rebuilt = spotify.map { it.copy(id = it.id + 500) }.toMutableList()
        rebuilt.add(0, e(1_012, "Different song"))
        val id = UpNext.resolve(rebuilt, QueueItem("Song 12", "Artist", id = 1_012))
        assertEquals(1_512L, id)
    }

    @Test
    fun aSongThatLeftTheQueueOrHasNoIdIsIgnored() {
        assertNull(UpNext.resolve(spotify, QueueItem("Gone", "Artist", id = 1_012)))
        assertNull(UpNext.resolve(spotify, QueueItem("Song 12", "Artist")))
        assertFalse(QueueItem("Song 12", "Artist").playable)
    }

    @Test
    fun aRepeatedSongPlaysItsNextOccurrence() {
        val q = listOf(e(1, "Loop"), e(2, "Now"), e(3, "Loop"))
        assertEquals(3L, UpNext.resolve(q, QueueItem("Loop", "Artist", id = 99), activeId = 2))
    }

    // ---- Commands on a fake controller ----

    private class FakeSession(
        override val packageName: String = "com.spotify.music",
        var entries: List<SessionQueueEntry> = emptyList(),
        var active: Long = QueueItem.NO_ID,
        var track: CurrentTrack? = null,
        var skipWorks: Boolean = true,
        var activity: Boolean = true,
    ) : SessionControls {
        val skipped = mutableListOf<Long>()
        var activityOpened = 0

        override fun queue() = entries
        override fun activeQueueItemId() = active
        override fun currentTrack() = track
        override fun skipToQueueItem(id: Long): Boolean {
            if (!skipWorks) return false
            skipped += id
            return true
        }
        override fun openSessionActivity(): Boolean {
            if (!activity) return false
            activityOpened++
            return true
        }
    }

    @Test
    fun skipToSendsTheResolvedIdToTheSession() {
        val s = FakeSession(entries = spotify, active = 1_010)
        assertEquals(QueueSkipResult.SENT, MediaCommands.skipTo(s, QueueItem("Song 11", "Artist", id = 1_011)))
        assertEquals(listOf(1_011L), s.skipped)
    }

    @Test
    fun anAppThatIgnoresTheCommandBreaksNothing() {
        // The app accepts the call but doesn't change track: nothing on our side waits for it or retries.
        val s = FakeSession(entries = spotify, active = 1_010)
        repeat(3) { assertEquals(QueueSkipResult.SENT, MediaCommands.skipTo(s, QueueItem("Song 11", "Artist", id = 1_011))) }
        assertEquals(listOf(1_011L, 1_011L, 1_011L), s.skipped)
        // A session whose binder died reports FAILED, without throwing.
        val dead = FakeSession(entries = spotify, skipWorks = false)
        assertEquals(QueueSkipResult.FAILED, MediaCommands.skipTo(dead, QueueItem("Song 11", "Artist", id = 1_011)))
    }

    @Test
    fun aSongNoLongerQueuedOrNoSessionSendsNothing() {
        val s = FakeSession(entries = spotify)
        assertEquals(QueueSkipResult.GONE, MediaCommands.skipTo(s, QueueItem("Gone", "Artist", id = 7)))
        assertTrue(s.skipped.isEmpty())
        assertEquals(QueueSkipResult.NO_SESSION, MediaCommands.skipTo(null, QueueItem("Song 11", "Artist", id = 1_011)))
    }

    @Test
    fun openAppUsesTheSessionActivityThenTheLaunchIntent() {
        val launched = mutableListOf<String>()
        val launch = { pkg: String -> launched += pkg; true }

        val s = FakeSession()
        assertTrue(MediaCommands.openApp("com.spotify.music", s, launch))
        assertEquals(1, s.activityOpened)
        assertTrue(launched.isEmpty())

        // No (or a cancelled) sessionActivity: the package's launch intent.
        val noActivity = FakeSession(activity = false)
        assertTrue(MediaCommands.openApp("com.spotify.music", noActivity, launch))
        assertEquals(listOf("com.spotify.music"), launched)

        // Another app than the card's session: its launch intent, never the card's session activity.
        assertTrue(MediaCommands.openApp("com.google.android.apps.youtube.music", s, launch))
        assertEquals(1, s.activityOpened)
        assertEquals("com.google.android.apps.youtube.music", launched.last())

        // Nothing to open at all.
        assertFalse(MediaCommands.openApp("not.installed", null) { false })
    }
}
