package ca.gibert.podcastplayer.download

import ca.gibert.podcastplayer.data.db.DownloadStatus
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class DownloadsTest {
    @Test
    fun `done and running downloads are never restarted`() {
        for (automatic in listOf(true, false)) {
            assertTrue(Downloads.shouldSkip(DownloadStatus.DONE, automatic))
            assertTrue(Downloads.shouldSkip(DownloadStatus.RUNNING, automatic))
        }
    }

    @Test
    fun `automatic request leaves a waiting download alone`() {
        assertTrue(Downloads.shouldSkip(DownloadStatus.QUEUED, automatic = true))
    }

    @Test
    fun `manual request replaces a waiting download`() {
        assertFalse(Downloads.shouldSkip(DownloadStatus.QUEUED, automatic = false))
    }

    @Test
    fun `missing, failed and cancelled downloads start`() {
        for (automatic in listOf(true, false)) {
            assertFalse(Downloads.shouldSkip(null, automatic))
            assertFalse(Downloads.shouldSkip(DownloadStatus.FAILED, automatic))
            assertFalse(Downloads.shouldSkip(DownloadStatus.CANCELLED, automatic))
        }
    }

    @Test
    fun `download job ids stay clear of WorkManager's range`() {
        for (episodeId in listOf(0L, 1L, 17_502L, 999_999_999L, 1_000_000_000L, Long.MAX_VALUE)) {
            val id = Downloads.jobId(episodeId)
            assertTrue(id >= Downloads.JOB_ID_BASE, "job id $id for episode $episodeId")
        }
        assertEquals(Downloads.JOB_ID_BASE + 42, Downloads.jobId(42))
    }

    @Test
    fun `big batches wait in the manual lane instead of each getting a job`() {
        assertTrue(Downloads.useUserInitiatedJobs(1))
        assertTrue(Downloads.useUserInitiatedJobs(Downloads.MAX_USER_INITIATED))
        assertFalse(Downloads.useUserInitiatedJobs(Downloads.MAX_USER_INITIATED + 1))
        assertFalse(Downloads.useUserInitiatedJobs(300))
    }
}
