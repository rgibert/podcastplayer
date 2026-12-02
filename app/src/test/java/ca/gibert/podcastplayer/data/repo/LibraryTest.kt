package ca.gibert.podcastplayer.data.repo

import ca.gibert.podcastplayer.data.db.FolderEntity
import ca.gibert.podcastplayer.data.db.PodcastEntity
import ca.gibert.podcastplayer.data.db.PodcastWithCounts
import ca.gibert.podcastplayer.data.settings.LibrarySort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class LibraryTest {
    private fun show(
        id: Long,
        title: String,
        added: Long = 0,
        latest: Long? = null,
        unplayed: Int = 0,
        folder: Long? = null,
    ) = PodcastWithCounts(
        podcast = PodcastEntity(
            id = id,
            feedUrl = "https://example.com/$id",
            title = title,
            author = null,
            description = null,
            artworkUrl = null,
            website = null,
            subscribedAt = added,
            latestEpisodeAt = latest,
        ),
        unplayedCount = unplayed,
        folderId = folder,
    )

    private fun folder(id: Long, name: String, created: Long = 0) =
        FolderEntity(id = id, name = name, createdAt = created)

    private fun List<LibraryItem>.labels() = map {
        when (it) {
            is LibraryItem.Show -> it.podcast.podcast.title
            is LibraryItem.Folder -> "[${it.folder.name}]"
        }
    }

    @Test
    fun podcastsInAFolderOnlyAppearInsideIt() {
        val items = Library.build(
            podcasts = listOf(show(1, "Alpha"), show(2, "Bravo", folder = 10), show(3, "Charlie", folder = 10)),
            folders = listOf(folder(10, "News")),
            sort = LibrarySort.NAME,
        )
        assertEquals(listOf("Alpha", "[News]"), items.labels())
        val news = assertIs<LibraryItem.Folder>(items[1])
        assertEquals(listOf("Bravo", "Charlie"), news.podcasts.map { it.podcast.title })
    }

    @Test
    fun nameSortMixesFoldersAndShowsIgnoringLeadingThe() {
        val items = Library.build(
            podcasts = listOf(show(1, "The Zebra Show"), show(2, "apple"), show(3, "Mango")),
            folders = listOf(folder(10, "Kids"), folder(11, "The Bees")),
            sort = LibrarySort.NAME,
        )
        assertEquals(listOf("apple", "[The Bees]", "[Kids]", "Mango", "The Zebra Show"), items.labels())
    }

    @Test
    fun latestEpisodeSortUsesNewestShowInsideTheFolder() {
        val items = Library.build(
            podcasts = listOf(
                show(1, "Old", latest = 100),
                show(2, "Mid", latest = 200),
                show(3, "InFolderOld", latest = 50, folder = 10),
                show(4, "InFolderNew", latest = 300, folder = 10),
            ),
            folders = listOf(folder(10, "F")),
            sort = LibrarySort.LATEST_EPISODE,
        )
        assertEquals(listOf("[F]", "Mid", "Old"), items.labels())
        val f = assertIs<LibraryItem.Folder>(items[0])
        assertEquals(listOf("InFolderNew", "InFolderOld"), f.podcasts.map { it.podcast.title })
    }

    @Test
    fun dateAddedSortUsesFolderCreationTime() {
        val items = Library.build(
            podcasts = listOf(show(1, "A", added = 100), show(2, "B", added = 300)),
            folders = listOf(folder(10, "F", created = 200)),
            sort = LibrarySort.DATE_ADDED,
        )
        assertEquals(listOf("B", "[F]", "A"), items.labels())
    }

    @Test
    fun emptyFoldersAreKeptAndUnplayedCountsAreSummed() {
        val items = Library.build(
            podcasts = listOf(show(1, "A", unplayed = 3, folder = 10), show(2, "B", unplayed = 4, folder = 10)),
            folders = listOf(folder(10, "Full"), folder(11, "Empty")),
            sort = LibrarySort.NAME,
        )
        assertEquals(listOf("[Empty]", "[Full]"), items.labels())
        assertEquals(0, assertIs<LibraryItem.Folder>(items[0]).unplayedCount)
        assertEquals(7, assertIs<LibraryItem.Folder>(items[1]).unplayedCount)
    }

    @Test
    fun showPointingAtAMissingFolderStaysAtTopLevel() {
        val items = Library.build(
            podcasts = listOf(show(1, "Orphan", folder = 99)),
            folders = emptyList(),
            sort = LibrarySort.NAME,
        )
        assertEquals(listOf("Orphan"), items.labels())
    }
}
