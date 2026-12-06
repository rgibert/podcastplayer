package ca.gibert.podcastplayer.download

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import ca.gibert.podcastplayer.PodcastPlayerApp

/**
 * Runs an episode download as ordinary (non-foreground) WorkManager work.
 *
 * Used for automatic downloads, for manual ones before Android 14, and as the
 * fallback when a user-initiated job can't be scheduled. It deliberately never
 * calls `setForeground`: WorkManager's foreground service can crash the app
 * with ForegroundServiceDidNotStartInTimeException when the app leaves the
 * foreground mid-start, and the system can't be stopped from throwing it.
 * Without it, a long download may be stopped (for example at WorkManager's
 * ten-minute limit); it then resumes from the `.part` file on the next run.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val container = (context.applicationContext as PodcastPlayerApp).container

    override suspend fun doWork(): Result {
        val episodeId = inputData.getLong(KEY_EPISODE_ID, -1)
        if (episodeId < 0) return Result.failure()

        val notificationId = EpisodeDownloader.notificationId(episodeId)
        return try {
            val outcome = EpisodeDownloader(container).run(episodeId, isStopped = { isStopped }) { title, bytes, total ->
                setProgress(workDataOf(KEY_BYTES to bytes, KEY_TOTAL to (total ?: -1L)))
                container.notifier.showDownloadProgress(
                    notificationId,
                    container.notifier.downloadProgress(title, bytes, total, episodeId),
                )
            }
            when (outcome) {
                EpisodeDownloader.Outcome.SUCCESS -> Result.success()
                EpisodeDownloader.Outcome.RETRY -> Result.retry()
                EpisodeDownloader.Outcome.FAILURE -> Result.failure()
            }
        } finally {
            container.notifier.cancelDownloadProgress(notificationId)
        }
    }

    companion object {
        const val KEY_EPISODE_ID = Downloads.KEY_EPISODE_ID
        const val KEY_BYTES = "bytes"
        const val KEY_TOTAL = "total"
    }
}
