package app.clahome.media.picks

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.flow.StateFlow

/** The three lists under the music card's chip switcher (docs/ROUND3.md section 5). */
enum class PickTab { UP_NEXT, RECENT, PLAYLISTS }

/** One cover. [key] is stable (a spotify: uri, or "queue:<id>:<song>"); [queueId] is set only for Up next items. */
data class Pick(
    val key: String,
    val title: String,
    val subtitle: String,
    val artUrl: String?,
    val kind: Kind,
    val queueId: Long? = null,
) {
    enum class Kind { TRACK, PLAYLIST, QUEUE_ITEM }
}

/** What one chip shows. */
sealed interface PickList {
    data object Loading : PickList
    data class Ready(val items: List<Pick>, val stale: Boolean = false) : PickList
    data object Empty : PickList
    data object NeedsSignIn : PickList
}

/** The music card's lists and actions. Implemented in media/picks, consumed by ui/home. */
interface MusicPicks {
    fun list(tab: PickTab): StateFlow<PickList>

    /** Plays [pick] on the car at once: queue items skip to the item; tracks and playlists use the Web API on the unit's Spotify device, else Spotify's media session on the unit, else (parked only) a spotify: deep link. */
    fun play(pick: Pick)

    /** Refreshes one list now (a chip was opened); rate-limited inside. */
    fun refresh(tab: PickTab)

    /** Opens the existing Spotify sign-in flow, asking for the extra scopes. */
    fun signIn()

    /** A cover downscaled to [sizePx], loaded off the main thread; null when unavailable. */
    suspend fun cover(url: String, sizePx: Int): ImageBitmap?
}
