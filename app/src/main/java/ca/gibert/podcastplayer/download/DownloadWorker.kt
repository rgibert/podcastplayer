package ca.gibert.podcastplayer.download

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import ca.gibert.podcastplayer.PodcastPlayerApp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Works through one lane of queued downloads ([Downloads.LANE_AUTO] or [Downloads.LANE_MANUAL]),
 * two at a time, as ordinary (non-foreground) WorkManager work. There is one of these jobs per
 * lane, not one per download: see [ca.gibert.podcastplayer.work.WorkQueue] for why.
 *
 * Used for automatic downloads, for manual ones before Android 14, and as the fallback when a
 * user-initiated job can't be scheduled. It deliberately never calls `setForeground`: WorkManager's
 * foreground service can crash the app with ForegroundServiceDidNotStartInTimeException when the
 * app leaves the foreground mid-start, and the system can't be stopped from throwing it. Without
 * it, the runner may be stopped (for example at WorkManager's ten-minute limit); WorkManager then
 * runs it again and each download resumes from its `.part` file.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val container = (context.applicationContext as PodcastPlayerApp).container
    private val dao = container.db.downloadDao()
    private val downloads = container.downloads

    override suspend fun doWork(): Result {
        // Per-episode jobs of earlier builds have no lane; their downloads were moved to one.
        val lane = inputData.getString(KEY_LANE) ?: return Result.success()
        dao.requeueRunning(lane)

        // Downloads this run has taken (running, done, or to retry on the next run).
        val taken = mutableSetOf<Long>()
        val claim = Mutex()
        val retry = AtomicBoolean(false)
        coroutineScope {
            repeat(PARALLEL) {
                launch {
                    while (!isStopped) {
                        val id = claim.withLock {
                            dao.nextQueued(lane, taken.toList())?.also { taken += it }
                        } ?: break
                        if (download(id) == EpisodeDownloader.Outcome.RETRY && !downloads.isCancelled(id)) retry.set(true)
                        downloads.clearCancelled(id)
                    }
                }
            }
        }
        // Failed attempts wait for WorkManager's backoff before the next try.
        return if (retry.get()) Result.retry() else Result.success()
    }

    private suspend fun download(episodeId: Long): EpisodeDownloader.Outcome {
        val notificationId = EpisodeDownloader.notificationId(episodeId)
        return try {
            EpisodeDownloader(container).run(
                episodeId,
                isStopped = { isStopped || downloads.isCancelled(episodeId) },
            ) { title, bytes, total ->
                container.notifier.showDownloadProgress(
                    notificationId,
                    container.notifier.downloadProgress(title, bytes, total, episodeId),
                )
            }
        } finally {
            container.notifier.cancelDownloadProgress(notificationId)
        }
    }

    companion object {
        const val KEY_LANE = "lane"

        /** Transfers at once per lane (and at most two overall: see [EpisodeDownloader]). */
        private const val PARALLEL = 2
    }
}
