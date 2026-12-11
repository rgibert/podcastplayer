package ca.gibert.podcastplayer.adskip

import android.content.Context
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ca.gibert.podcastplayer.PodcastPlayerApp
import ca.gibert.podcastplayer.data.db.AdCheckEntity
import ca.gibert.podcastplayer.data.db.AdCheckState
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.work.WorkQueue
import io.sentry.Sentry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Works through the ad check queue (the `ad_checks` table), one episode at a time: checks are
 * CPU-heavy, so this never runs on a low battery. The user's own checks go first, and one asked
 * for while an automatic check runs interrupts it; the interrupted check resumes later from its
 * saved partial fingerprint, as does one the system stops.
 *
 * There is only ever one of these jobs ([NAME]); see [WorkQueue] for why.
 */
class AdAnalysisWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val container = (context.applicationContext as PodcastPlayerApp).container
    private val dao = container.db.adSkipDao()

    /** The running check's progress (0..1), written by the decoder thread. */
    @Volatile private var progress = 0f

    override suspend fun doWork(): Result {
        dao.requeueRunningChecks()
        dao.pruneChecks()
        while (!isStopped) {
            val check = dao.nextCheck() ?: break
            runCheck(check)
        }
        return Result.success()
    }

    private suspend fun runCheck(check: AdCheckEntity) {
        val episodeId = check.episodeId
        val episode = container.db.episodeDao().get(episodeId)
        val title = episode?.title ?: "Episode"
        val notificationId = notificationId(episodeId)
        dao.setCheckState(episodeId, AdCheckState.RUNNING)
        progress = check.progress
        // Set when a check the user asked for is waiting behind this automatic one.
        val preempted = AtomicBoolean(false)
        val interrupted = { isStopped || preempted.get() || container.adSkipRepository.isCancelled(episodeId) }
        val trace = AdCheckTrace(applicationContext, check.manual, resumed = check.progress > 0f, episode?.durationSec)
        trace.sample(progress)
        // Why an interrupted check stopped, for the trace.
        val interruption = {
            when {
                isStopped -> AdCheckTrace.Outcome.STOPPED
                preempted.get() -> AdCheckTrace.Outcome.PREEMPTED
                else -> AdCheckTrace.Outcome.CANCELLED
            }
        }
        try {
            coroutineScope {
                val reporter = launch {
                    while (isActive) {
                        trace.sample(progress)
                        dao.setCheckProgress(episodeId, progress)
                        container.notifier.showAdDetectionProgress(
                            notificationId,
                            container.notifier.adDetectionProgress(title, progress, episodeId),
                        )
                        if (!check.manual && dao.hasWaitingManualCheck()) preempted.set(true)
                        delay(PROGRESS_INTERVAL_MS)
                    }
                }
                try {
                    container.adSkipRepository.analyze(
                        episodeId,
                        force = check.manual,
                        isStopped = interrupted,
                        onProgress = { progress = it },
                        trace = trace.span,
                    )
                } finally {
                    reporter.cancel()
                    container.notifier.cancelAdDetectionProgress(notificationId)
                }
            }
            // analyze() returns early when interrupted; only an uninterrupted check is done.
            if (interrupted()) {
                trace.finish(interruption(), progress, stopReason())
                requeue(episodeId, progress)
            } else {
                trace.finish(AdCheckTrace.Outcome.DONE, progress, queuedAt = check.requestedAt)
                dao.deleteCheck(episodeId)
            }
        } catch (e: CancellationException) {
            // The decoder throws this when interrupted; the worker's own cancellation too.
            trace.finish(interruption(), progress, stopReason())
            requeue(episodeId, progress)
            if (isStopped || !interrupted()) {
                // Stopped by WorkManager (constraints, quota, time limit): it runs us again later.
                Sentry.addBreadcrumb("Ad analysis stopped")
                throw e
            }
        } catch (e: IOException) {
            // A file the platform can't decode won't decode next time either.
            ErrorReports.handled(e, "ad_analysis", network = false)
            trace.finish(AdCheckTrace.Outcome.FAILED, progress, error = e)
            fail(episodeId, "The audio couldn't be decoded")
        } catch (e: OutOfMemoryError) {
            ErrorReports.handled(e, "ad_analysis", network = false)
            trace.finish(AdCheckTrace.Outcome.OUT_OF_MEMORY, progress, error = e)
            fail(episodeId, "Not enough memory to analyse this episode")
        } finally {
            // Anything else that escapes; does nothing when the run already finished its trace.
            trace.finish(AdCheckTrace.Outcome.ERROR, progress)
            container.adSkipRepository.clearCancelled(episodeId)
        }
    }

    /** WorkManager's reason for stopping this worker, when it has (Android 12 and up). */
    private fun stopReason(): Int? =
        if (isStopped && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason else null

    /** Back in the queue, keeping its progress and partial fingerprint. A cancelled check's row is gone, so this does nothing. */
    private suspend fun requeue(episodeId: Long, progress: Float) = withContext(NonCancellable) {
        dao.setCheckProgress(episodeId, progress)
        dao.setCheckState(episodeId, AdCheckState.WAITING)
    }

    private suspend fun fail(episodeId: Long, message: String) {
        dao.saveCheckPartial(episodeId, null, null)
        dao.setCheckState(episodeId, AdCheckState.FAILED, message)
    }

    companion object {
        /** The one runner's unique work name. */
        const val NAME = "ad-checks"
        private const val TAG = "ad-check-runner"

        /** Tag of the per-episode jobs of earlier builds. */
        private const val LEGACY_TAG = "ad-analysis"
        private const val PROGRESS_INTERVAL_MS = 1_000L
        private const val NOTIFICATION_ID_BASE = 40_000

        fun notificationId(episodeId: Long): Int = NOTIFICATION_ID_BASE + (episodeId % 100_000).toInt()

        /** Makes sure the runner will look at the queue. */
        suspend fun kick(context: Context) = WorkQueue.kick(context, NAME, ::request)

        private fun request(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<AdAnalysisWorker>()
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .addTag(TAG)
            .build()

        /** Drops the per-episode jobs of earlier builds; their episodes are queued again by the catch-up. */
        fun cancelLegacy(context: Context) {
            WorkManager.getInstance(context).cancelAllWorkByTag(LEGACY_TAG)
        }
    }
}
