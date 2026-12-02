package ca.gibert.podcastplayer.data.repo

import ca.gibert.podcastplayer.data.db.FolderEntity
import ca.gibert.podcastplayer.data.db.PodcastWithCounts
import ca.gibert.podcastplayer.data.settings.LibrarySort

/** One tile in the Podcasts grid: a show, or a folder of shows. */
sealed interface LibraryItem {
    val key: String

    data class Show(val podcast: PodcastWithCounts) : LibraryItem {
        override val key get() = "p${podcast.podcast.id}"
    }

    data class Folder(val folder: FolderEntity, val podcasts: List<PodcastWithCounts>) : LibraryItem {
        override val key get() = "f${folder.id}"
        val unplayedCount: Int get() = podcasts.sumOf { it.unplayedCount }
        val latestEpisodeAt: Long? get() = podcasts.mapNotNull { it.podcast.latestEpisodeAt }.maxOrNull()
    }
}

object Library {
    /** Sort key used for "Name": case-insensitive, ignoring a leading "The ". */
    fun nameKey(name: String): String = name.lowercase().trim().removePrefix("the ")

    fun sortPodcasts(list: List<PodcastWithCounts>, sort: LibrarySort): List<PodcastWithCounts> =
        when (sort) {
            LibrarySort.NAME -> list.sortedBy { nameKey(it.podcast.title) }
            LibrarySort.DATE_ADDED -> list.sortedByDescending { it.podcast.subscribedAt }
            LibrarySort.LATEST_EPISODE -> list.sortedByDescending { it.podcast.latestEpisodeAt ?: 0L }
        }

    /**
     * Builds the top level of the library. Podcasts in a folder are shown only inside it.
     * Folders sort alongside shows using the same order: by name, by when the folder was
     * created, or by the newest episode of any show inside. Empty folders are kept.
     */
    fun build(
        podcasts: List<PodcastWithCounts>,
        folders: List<FolderEntity>,
        sort: LibrarySort,
    ): List<LibraryItem> {
        val folderIds = folders.mapTo(HashSet()) { it.id }
        val byFolder = podcasts.filter { it.folderId in folderIds }.groupBy { it.folderId }
        val items = buildList {
            podcasts.filter { it.folderId == null || it.folderId !in folderIds }
                .forEach { add(LibraryItem.Show(it)) }
            folders.forEach { f ->
                add(LibraryItem.Folder(f, sortPodcasts(byFolder[f.id].orEmpty(), sort)))
            }
        }
        return when (sort) {
            LibrarySort.NAME -> items.sortedBy {
                when (it) {
                    is LibraryItem.Show -> nameKey(it.podcast.podcast.title)
                    is LibraryItem.Folder -> nameKey(it.folder.name)
                }
            }
            LibrarySort.DATE_ADDED -> items.sortedByDescending {
                when (it) {
                    is LibraryItem.Show -> it.podcast.podcast.subscribedAt
                    is LibraryItem.Folder -> it.folder.createdAt
                }
            }
            LibrarySort.LATEST_EPISODE -> items.sortedByDescending {
                when (it) {
                    is LibraryItem.Show -> it.podcast.podcast.latestEpisodeAt
                    is LibraryItem.Folder -> it.latestEpisodeAt
                } ?: 0L
            }
        }
    }
}
