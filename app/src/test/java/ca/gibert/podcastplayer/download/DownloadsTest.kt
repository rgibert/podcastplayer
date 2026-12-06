package ca.gibert.podcastplayer.download

import ca.gibert.podcastplayer.data.db.DownloadStatus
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
}
