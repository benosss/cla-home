package app.clahome.media

import app.clahome.core.QueueItem

/** One entry of a media session's queue, as the Up next logic sees it (`MediaSession.QueueItem` in production). */
internal data class SessionQueueEntry(
    val id: Long,
    val title: String?,
    val subtitle: String?,
    /** `MediaDescription.mediaId`, to find the current item when the app doesn't report it. */
    val mediaId: String? = null,
)

/** What identifies the song on the card, to find it in the queue when the active queue id doesn't. */
internal data class CurrentTrack(val title: String?, val artist: String?, val mediaId: String?)

/**
 * "Up next" from a session queue (REQUIREMENTS D6). Pure, unit-tested.
 *
 * The current item is found by the session's `activeQueueItemId`; when the app doesn't report it (UNKNOWN_ID) or it
 * isn't in the list (it changed before the new queue arrived), by media id, then by title and artist. The entries
 * after it are Up next. When the current item isn't in the queue at all (apps whose queue holds only what's next),
 * the whole queue is.
 */
internal object UpNext {

    /** Where the current item is in [queue], or -1. */
    fun currentIndex(queue: List<SessionQueueEntry>, activeId: Long, current: CurrentTrack?): Int {
        if (activeId != QueueItem.NO_ID) {
            val byId = queue.indexOfFirst { it.id == activeId }
            if (byId >= 0) return byId
        }
        if (current == null) return -1
        current.mediaId?.takeIf { it.isNotBlank() }?.let { id ->
            val byMediaId = queue.indexOfFirst { it.mediaId == id }
            if (byMediaId >= 0) return byMediaId
        }
        val title = current.title?.takeIf { it.isNotBlank() } ?: return -1
        return queue.indexOfFirst { it.title == title && (current.artist == null || it.subtitle == null || it.subtitle == current.artist) }
    }

    /** Up to [max] playable entries after the current one, in queue order. Entries without a title are skipped. */
    fun after(queue: List<SessionQueueEntry>, activeId: Long, current: CurrentTrack?, max: Int): List<SessionQueueEntry> {
        if (queue.isEmpty() || max <= 0) return emptyList()
        val start = currentIndex(queue, activeId, current) + 1
        return queue.asSequence().drop(start).filter { !it.title.isNullOrBlank() }.take(max).toList()
    }

    /**
     * The queue id to skip to for [item], checked against the session's queue right now. Ids can be renumbered when an
     * app rebuilds its queue, so the id must still carry the same title; otherwise the entry with that title (the first
     * after the current one, so a repeated song plays its next occurrence). null = it's gone: ignore the tap.
     */
    fun resolve(queue: List<SessionQueueEntry>, item: QueueItem, activeId: Long = QueueItem.NO_ID, current: CurrentTrack? = null): Long? {
        if (!item.playable) return null
        queue.firstOrNull { it.id == item.id }?.let { if (it.title == item.title) return it.id }
        val start = currentIndex(queue, activeId, current) + 1
        val sameTitle = queue.drop(start).firstOrNull { it.title == item.title && (item.artist == null || it.subtitle == item.artist) }
        return sameTitle?.id
    }
}

/**
 * The parts of a media session that Up next and "open the song in its app" use: `MediaController` in production,
 * fakes in tests. Calls may do binder IO; none may throw (implementations catch and report false/empty).
 */
internal interface SessionControls {
    val packageName: String

    /** The queue right now; empty when the app shares none. */
    fun queue(): List<SessionQueueEntry>

    /** `PlaybackState.activeQueueItemId`, [QueueItem.NO_ID] when unknown. */
    fun activeQueueItemId(): Long

    fun currentTrack(): CurrentTrack?

    /** Sends `skipToQueueItem`. False if the call failed (dead session). */
    fun skipToQueueItem(id: Long): Boolean

    /** Sends the session's `sessionActivity` (the app at the current song). False if there is none or it failed. */
    fun openSessionActivity(): Boolean
}

/** What a command did, for the fixed-string log line (never titles). */
internal enum class QueueSkipResult { SENT, GONE, FAILED, NO_SESSION }

internal object MediaCommands {

    /** Plays [item] from Up next on [session], after checking it is still in the session's queue. */
    fun skipTo(session: SessionControls?, item: QueueItem): QueueSkipResult {
        if (session == null) return QueueSkipResult.NO_SESSION
        val id = UpNext.resolve(session.queue(), item, session.activeQueueItemId(), session.currentTrack()) ?: return QueueSkipResult.GONE
        return if (session.skipToQueueItem(id)) QueueSkipResult.SENT else QueueSkipResult.FAILED
    }

    /**
     * Opens [packageName]: at the current song through [session]'s activity when that session belongs to it, else
     * through [launchApp] (the package's launch intent). Returns false when neither worked.
     */
    fun openApp(packageName: String, session: SessionControls?, launchApp: (String) -> Boolean): Boolean {
        if (session != null && session.packageName == packageName && session.openSessionActivity()) return true
        return launchApp(packageName)
    }
}
