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
    /** The loaded episode is archived by the player, so it moves on to Up Next first. */
    fun archive(ids: List<Long>) = launch {
        val rest = ids.filterNot { c.player.finishIfLoaded(it, archive = true) }
        if (rest.isNotEmpty()) c.podcasts.archive(rest)
    }
    fun unarchive(ids: List<Long>) = launch { c.podcasts.unarchive(ids) }

    /** [archived] makes the archive swipe toggle, so it unarchives an already-archived episode. */
    fun swipe(action: SwipeAction, id: Long, archived: Boolean = false) {
        when (action) {
            SwipeAction.NONE -> Unit
            SwipeAction.PLAY_NEXT -> playNext(listOf(id))
            SwipeAction.PLAY_LAST -> playLast(listOf(id))
            SwipeAction.ARCHIVE -> if (archived) unarchive(listOf(id)) else archive(listOf(id))
            SwipeAction.DOWNLOAD -> download(listOf(id))
        }
    }

    private fun launch(block: suspend () -> Unit) {
        c.appScope.launch { block() }
    }
}
