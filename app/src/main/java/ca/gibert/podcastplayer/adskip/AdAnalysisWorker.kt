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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/**
 * Looks for ads in one downloaded episode. CPU-heavy, so one at a time and not on a low battery.
 * Reports [KEY_PROGRESS] (0..1) and shows a progress notification.
 *
 * Checks run one after another as a single WorkManager chain ([QUEUE_NAME]), so only one check
 * is ever a scheduled job. (They used to be one job each, all started at once and then blocked
 * on an in-process lock: the blocked ones held the app's job slots and background job quota
 * doing nothing, were stopped at the 10-minute limit, and sat in "Waiting".) A check never
 * returns failure, because a failed link would fail every check queued after it; a check that
 * couldn't be done succeeds with [KEY_ERROR] set instead.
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
        progress = 0f
        setProgress(workDataOf(KEY_PROGRESS to 0f))
        return try {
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
            Result.success(workDataOf(KEY_EPISODE_ID to episodeId, KEY_FINISHED_AT to System.currentTimeMillis()))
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

    /** Succeeds with an error so the checks queued after this one still run. */
    private fun failure(episodeId: Long, message: String) =
        Result.success(
            workDataOf(KEY_EPISODE_ID to episodeId, KEY_ERROR to message, KEY_FINISHED_AT to System.currentTimeMillis()),
        )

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

        /** The one chain every check runs in, in the order queued. */
        const val QUEUE_NAME = "ad-analysis-queue"

        fun episodeTag(episodeId: Long) = EPISODE_TAG_PREFIX + episodeId

        /**
         * Appends a check to the queue, unless one for this episode is already waiting or running.
         * [force] analyses even when the podcast's ad skipping is off (a manual check).
         */
        suspend fun enqueue(context: Context, episodeId: Long, force: Boolean = false) = enqueueLock.withLock {
            val workManager = WorkManager.getInstance(context)
            val pending = workManager.getWorkInfosByTagFlow(episodeTag(episodeId)).first()
                .any { !it.state.isFinished }
            if (pending) return@withLock
            val request = OneTimeWorkRequestBuilder<AdAnalysisWorker>()
                .setInputData(workDataOf(KEY_EPISODE_ID to episodeId, KEY_FORCE to force))
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .addTag(TAG)
                .addTag(episodeTag(episodeId))
                .build()
            // APPEND_OR_REPLACE: a cancelled chain is replaced rather than cancelling this check too.
            workManager.enqueueUniqueWork(QUEUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        /** Makes check-then-enqueue atomic, so two callers can't queue the same episode twice. */
        private val enqueueLock = Mutex()

        /**
         * The status that matters among an episode's checks: a waiting or running one if any,
         * otherwise the most recent finished one.
         */
        fun current(infos: List<WorkInfo>): WorkInfo? =
            infos.firstOrNull { !it.state.isFinished }
                ?: infos.maxByOrNull { it.outputData.getLong(KEY_FINISHED_AT, 0L) }

        private const val KEY_FINISHED_AT = "finishedAt"

        /** The episode a work item is for, from its tags. */
        fun episodeIdOf(info: WorkInfo): Long? =
            info.tags.firstOrNull { it.startsWith(EPISODE_TAG_PREFIX) }?.removePrefix(EPISODE_TAG_PREFIX)?.toLongOrNull()
    }
}
