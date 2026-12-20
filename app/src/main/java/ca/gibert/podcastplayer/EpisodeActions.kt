package ca.gibert.podcastplayer

import ca.gibert.podcastplayer.data.settings.SwipeAction
import kotlinx.coroutines.launch

/** Fire-and-forget episode actions shared by every screen. */
class EpisodeActions(private val c: AppContainer) {
    fun play(id: Long) = c.player.play(id)
    fun playNext(ids: List<Long>) = launch { c.queue.playNext(ids) }
    fun playLast(ids: List<Long>) = launch { c.queue.playLast(ids) }
    fun removeFromQueue(id: Long) = launch { c.queue.remove(id) }
    fun download(ids: List<Long>) = launch { c.downloads.enqueue(ids) }
    fun deleteDownload(ids: List<Long>) = launch { c.downloads.deleteAll(ids) }
    /** The loaded episode is finished by the player, so it moves on instead of saving it back to in progress. */
    fun markPlayed(ids: List<Long>) = launch {
        val rest = ids.filterNot { c.player.finishIfLoaded(it) }
        if (rest.isNotEmpty()) c.podcasts.markPlayed(rest)
    }
    fun markUnplayed(ids: List<Long>) = launch { c.podcasts.markUnplayed(ids) }

    /**
     * [played] makes the played swipe toggle, so it marks an already-played episode unplayed.
     * [queued] does the same for the play-next swipe: an episode already in Up Next is removed.
     */
    fun swipe(action: SwipeAction, id: Long, played: Boolean = false, queued: Boolean = false) {
        when (action) {
            SwipeAction.NONE -> Unit
            SwipeAction.PLAY_NEXT -> if (queued) removeFromQueue(id) else playNext(listOf(id))
            SwipeAction.PLAY_LAST -> playLast(listOf(id))
            SwipeAction.TOGGLE_PLAYED -> if (played) markUnplayed(listOf(id)) else markPlayed(listOf(id))
            SwipeAction.DOWNLOAD -> download(listOf(id))
        }
    }

    private fun launch(block: suspend () -> Unit) {
        c.appScope.launch { block() }
    }
}
