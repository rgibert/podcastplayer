package ca.gibert.podcastplayer.adskip

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import ca.gibert.podcastplayer.PodcastPlayerApp
import ca.gibert.podcastplayer.monitoring.ErrorReports
import io.sentry.Sentry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.IOException

/**
 * Looks for ads in one downloaded episode. CPU-heavy, so one at a time and not on a low battery.
 * Reports [KEY_PROGRESS] (0..1, or -1 while waiting for another check) and shows a progress notification.
 */
class AdAnalysisWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val container = (context.applicationContext as PodcastPlayerApp).container

    @Volatile private var progress = -1f
    private var title = "Episode"

    override suspend fun doWork(): Result {
        val episodeId = inputData.getLong(KEY_EPISODE_ID, -1)
        if (episodeId < 0) return Result.failure()
        val force = inputData.getBoolean(KEY_FORCE, false)
        title = container.db.episodeDao().get(episodeId)?.title ?: title
        setProgress(workDataOf(KEY_PROGRESS to -1f))
        return gate.withPermit {
            progress = 0f
            try {
                coroutineScope {
                    val reporter = launch {
                        while (isActive) {
                            val p = progress
                            setProgress(workDataOf(KEY_PROGRESS to p))
                            showNotification(p)
                            delay(PROGRESS_INTERVAL_MS)
                        }
                    }
                    try {
                        container.adSkipRepository.analyze(
                            episodeId,
                            force = force,
                            isStopped = { isStopped },
                            onProgress = { progress = it },
                        )
                    } finally {
                        reporter.cancel()
                        container.notifier.cancelAdDetectionProgress(notificationId())
                    }
                }
                Result.success(workDataOf(KEY_EPISODE_ID to episodeId))
            } catch (e: CancellationException) {
                // Stopped by WorkManager (constraints, quota, or cancelled): it reschedules the work.
                Sentry.addBreadcrumb("Ad analysis stopped")
                throw e
            } catch (e: IOException) {
                // A file the platform can't decode won't decode next time either.
                ErrorReports.handled(e, "ad_analysis", network = false)
                failure(episodeId, "The audio couldn't be decoded")
            } catch (e: OutOfMemoryError) {
                ErrorReports.handled(e, "ad_analysis", network = false)
                failure(episodeId, "Not enough memory to analyse this episode")
            }
        }
    }

    private fun failure(episodeId: Long, message: String) =
        Result.failure(workDataOf(KEY_EPISODE_ID to episodeId, KEY_ERROR to message))

    /**
     * A plain notification, not a foreground service: the app declares none for background
     * work (see the manifest), and a check only takes a minute or so.
     */
    private fun showNotification(p: Float) {
        container.notifier.showAdDetectionProgress(notificationId(), container.notifier.adDetectionProgress(title, p, id))
    }

    private fun notificationId(): Int =
        NOTIFICATION_ID_BASE + (inputData.getLong(KEY_EPISODE_ID, 0) % 100_000).toInt()

    companion object {
        const val TAG = "ad-analysis"
        const val KEY_EPISODE_ID = "episodeId"
        const val KEY_PROGRESS = "progress"
        const val KEY_ERROR = "error"
        private const val KEY_FORCE = "force"
        private const val EPISODE_TAG_PREFIX = "ad-episode-"
        private const val PROGRESS_INTERVAL_MS = 1_000L
        private const val NOTIFICATION_ID_BASE = 40_000
        private val gate = Semaphore(1)

        fun workName(episodeId: Long) = "ad-analysis-$episodeId"

        /** [force] analyses even when the podcast's ad skipping is off (a manual check). */
        fun enqueue(context: Context, episodeId: Long, force: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<AdAnalysisWorker>()
                .setInputData(workDataOf(KEY_EPISODE_ID to episodeId, KEY_FORCE to force))
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .addTag(TAG)
                .addTag(EPISODE_TAG_PREFIX + episodeId)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(workName(episodeId), ExistingWorkPolicy.KEEP, request)
        }

        /** The episode a work item is for, from its tags. */
        fun episodeIdOf(info: WorkInfo): Long? =
            info.tags.firstOrNull { it.startsWith(EPISODE_TAG_PREFIX) }?.removePrefix(EPISODE_TAG_PREFIX)?.toLongOrNull()
    }
}
