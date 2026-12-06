package ca.gibert.podcastplayer.data.repo

import ca.gibert.podcastplayer.data.db.FolderEntity
import ca.gibert.podcastplayer.data.db.PodcastWithCounts
import ca.gibert.podcastplayer.data.settings.LibrarySort

/** One tile in the Podcasts grid: a show, or a folder of shows. */
sealed interface LibraryItem {
    val key: String

    data class Show(val podcast: PodcastWithCounts) : LibraryItem {
        override val key get() = Library.podcastKey(podcast.podcast.id)
    }

    data class Folder(val folder: FolderEntity, val podcasts: List<PodcastWithCounts>) : LibraryItem {
        override val key get() = Library.folderKey(folder.id)
        val unplayedCount: Int get() = podcasts.sumOf { it.unplayedCount }
        val latestEpisodeAt: Long? get() = podcasts.mapNotNull { it.podcast.latestEpisodeAt }.maxOrNull()
    }
}

object Library {
    /** Sort key used for "Name": case-insensitive, ignoring a leading "The ". */
    fun nameKey(name: String): String = name.lowercase().trim().removePrefix("the ")

    /** Tile key of a show, also its key in the custom order. */
    fun podcastKey(podcastId: Long): String = "p$podcastId"

    /** Tile key of a folder, also its key in the custom order. */
    fun folderKey(folderId: Long): String = "f$folderId"

    /**
     * Custom order: tiles that have a position come in that order. Tiles without one
     * (subscribed or created since the last drag) come first, newest first.
     */
    private fun <T> manual(order: Map<String, Int>, key: (T) -> String, added: (T) -> Long): Comparator<T> =
        compareBy<T> { order[key(it)] != null }
            .thenBy { order[key(it)] ?: 0 }
            .thenByDescending { added(it) }

    fun sortPodcasts(
        list: List<PodcastWithCounts>,
        sort: LibrarySort,
        order: Map<String, Int> = emptyMap(),
    ): List<PodcastWithCounts> =
        when (sort) {
            LibrarySort.NAME -> list.sortedBy { nameKey(it.podcast.title) }
            LibrarySort.DATE_ADDED -> list.sortedByDescending { it.podcast.subscribedAt }
            LibrarySort.LATEST_EPISODE -> list.sortedByDescending { it.podcast.latestEpisodeAt ?: 0L }
            LibrarySort.MANUAL -> list.sortedWith(
                manual(order, { podcastKey(it.podcast.id) }, { it.podcast.subscribedAt }),
            )
        }

    /**
     * Builds the top level of the library. Podcasts in a folder are shown only inside it.
     * Folders sort alongside shows using the same order: by name, by when the folder was
     * created, by the newest episode of any show inside, or by the custom [order].
     * Empty folders are kept.
     */
    fun build(
        podcasts: List<PodcastWithCounts>,
        folders: List<FolderEntity>,
        sort: LibrarySort,
        order: Map<String, Int> = emptyMap(),
    ): List<LibraryItem> {
        val folderIds = folders.mapTo(HashSet()) { it.id }
        val byFolder = podcasts.filter { it.folderId in folderIds }.groupBy { it.folderId }
        val items = buildList {
            podcasts.filter { it.folderId == null || it.folderId !in folderIds }
                .forEach { add(LibraryItem.Show(it)) }
            folders.forEach { f ->
                add(LibraryItem.Folder(f, sortPodcasts(byFolder[f.id].orEmpty(), sort, order)))
            }
        }
        return when (sort) {
            LibrarySort.NAME -> items.sortedBy {
                when (it) {
                    is LibraryItem.Show -> nameKey(it.podcast.podcast.title)
                    is LibraryItem.Folder -> nameKey(it.folder.name)
                }
            }
            LibrarySort.DATE_ADDED -> items.sortedByDescending { it.addedAt }
            LibrarySort.LATEST_EPISODE -> items.sortedByDescending {
                when (it) {
                    is LibraryItem.Show -> it.podcast.podcast.latestEpisodeAt
                    is LibraryItem.Folder -> it.latestEpisodeAt
                } ?: 0L
            }
            LibrarySort.MANUAL -> items.sortedWith(manual(order, { it.key }, { it.addedAt }))
        }
    }

    private val LibraryItem.addedAt: Long
        get() = when (this) {
            is LibraryItem.Show -> podcast.podcast.subscribedAt
            is LibraryItem.Folder -> folder.createdAt
        }

    /**
     * The positions that reproduce [items] (as built by [build]) as a custom order: the top
     * level, and the shows inside each folder. Saved when the first drag switches the
     * library to the custom order, so nothing else moves.
     */
    fun positionsOf(items: List<LibraryItem>): Map<String, Int> = buildMap {
        items.forEachIndexed { i, item ->
            put(item.key, i)
            if (item is LibraryItem.Folder) {
                item.podcasts.forEachIndexed { j, p -> put(podcastKey(p.podcast.id), j) }
            }
        }
    }
}
