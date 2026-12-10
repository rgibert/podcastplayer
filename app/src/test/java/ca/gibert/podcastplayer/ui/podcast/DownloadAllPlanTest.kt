package ca.gibert.podcastplayer.ui.podcast

import ca.gibert.podcastplayer.data.db.DownloadEntity
import ca.gibert.podcastplayer.data.db.DownloadStatus
import ca.gibert.podcastplayer.data.db.EpisodeEntity
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast
import ca.gibert.podcastplayer.data.db.PodcastEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadAllPlanTest {
    private val podcast = PodcastEntity(
        id = 1, feedUrl = "https://x.example/feed", title = "Show", author = null,
        description = null, artworkUrl = null, website = null, subscribedAt = 0,
    )

    private fun episode(id: Long, status: DownloadStatus? = null, length: Long? = 1_000) = EpisodeWithPodcast(
        episode = EpisodeEntity(
            id = id, podcastId = 1, guid = "g$id", title = "Ep $id", description = null, pubDate = id,
            durationSec = null, enclosureUrl = "https://x.example/$id.mp3", enclosureType = "audio/mpeg",
            enclosureLength = length, imageUrl = null,
        ),
        podcast = podcast,
        download = status?.let { DownloadEntity(episodeId = id, status = it, localPath = if (it == DownloadStatus.DONE) "/f" else null) },
    )

    @Test
    fun `skips downloaded, running and waiting episodes, keeping list order`() {
        val plan = DownloadAllPlan.of(
            listOf(
                episode(5),
                episode(4, DownloadStatus.DONE),
                episode(3, DownloadStatus.RUNNING),
                episode(2, DownloadStatus.QUEUED),
                episode(1, DownloadStatus.FAILED),
                episode(0, DownloadStatus.CANCELLED),
            ),
        )
        assertEquals(listOf(5L, 1L, 0L), plan.episodeIds)
        assertEquals(3, plan.count)
    }

    @Test
    fun `adds up known sizes and flags missing ones`() {
        val complete = DownloadAllPlan.of(listOf(episode(1, length = 100), episode(2, length = 250)))
        assertEquals(350, complete.knownBytes)
        assertFalse(complete.sizeIncomplete)

        val partial = DownloadAllPlan.of(listOf(episode(1, length = 100), episode(2, length = null), episode(3, length = 0)))
        assertEquals(100, partial.knownBytes)
        assertTrue(partial.sizeIncomplete)
    }

    @Test
    fun `nothing to do when everything is downloaded`() {
        val plan = DownloadAllPlan.of(listOf(episode(1, DownloadStatus.DONE)))
        assertEquals(0, plan.count)
        assertEquals(0, plan.knownBytes)
    }
}
