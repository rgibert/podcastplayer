package ca.gibert.podcastplayer.ui.podcast

import ca.gibert.podcastplayer.data.db.DownloadStatus
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast

/** What "Download all" on a podcast's page would fetch. */
data class DownloadAllPlan(
    /** In list order, so the downloads start with the episodes at the top. */
    val episodeIds: List<Long>,
    /** Sum of the feed's enclosure sizes, for the episodes that give one. */
    val knownBytes: Long,
    /** Some episodes give no size, so [knownBytes] is a lower bound. */
    val sizeIncomplete: Boolean,
) {
    val count get() = episodeIds.size

    companion object {
        /**
         * The [episodes] (as listed on the page) that aren't downloaded, downloading or waiting.
         * Failed and cancelled downloads are tried again.
         */
        fun of(episodes: List<EpisodeWithPodcast>): DownloadAllPlan {
            val todo = episodes.filter { needsDownload(it.download?.status) }
            val sizes = todo.map { it.episode.enclosureLength?.takeIf { len -> len > 0 } }
            return DownloadAllPlan(
                episodeIds = todo.map { it.episode.id },
                knownBytes = sizes.sumOf { it ?: 0L },
                sizeIncomplete = sizes.any { it == null },
            )
        }

        fun needsDownload(status: DownloadStatus?): Boolean = when (status) {
            DownloadStatus.DONE, DownloadStatus.RUNNING, DownloadStatus.QUEUED -> false
            DownloadStatus.FAILED, DownloadStatus.CANCELLED, null -> true
        }
    }
}
