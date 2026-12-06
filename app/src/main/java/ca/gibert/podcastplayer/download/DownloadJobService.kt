package ca.gibert.podcastplayer.download

import android.app.job.JobParameters
import android.app.job.JobService
import androidx.annotation.RequiresApi
import ca.gibert.podcastplayer.PodcastPlayerApp
import ca.gibert.podcastplayer.monitoring.ErrorReports
import io.sentry.Sentry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs a download the user asked for as a user-initiated data transfer job
 * (Android 14+). The system keeps these running with the app in the
 * background, shows them in the Task Manager and owns the notification, so
 * no foreground service is involved. See [Downloads.enqueue] for when this
 * path is used.
 */
@RequiresApi(34)
class DownloadJobService : JobService() {

    private class Running(val episodeId: Long) {
        @Volatile var stopped = false
        @Volatile var stoppedByUser = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val running = ConcurrentHashMap<Int, Running>()

    override fun onStartJob(params: JobParameters): Boolean {
        val episodeId = params.extras.getLong(Downloads.KEY_EPISODE_ID, -1)
        if (episodeId < 0) return false
        val container = (application as PodcastPlayerApp).container
        val notificationId = EpisodeDownloader.notificationId(episodeId)

        // A user-initiated job must post its notification right away.
        setNotification(
            params,
            notificationId,
            container.notifier.downloadProgress("Downloading", 0, null, episodeId),
            JobService.JOB_END_NOTIFICATION_POLICY_REMOVE,
        )

        val state = Running(episodeId)
        running[params.jobId] = state
        scope.launch {
            val outcome = try {
                EpisodeDownloader(container).run(episodeId, isStopped = { state.stopped }) { title, bytes, total ->
                    // Once stopped, the system no longer accepts calls for this job.
                    if (!state.stopped) {
                        setNotification(
                            params,
                            notificationId,
                            container.notifier.downloadProgress(title, bytes, total, episodeId),
                            JobService.JOB_END_NOTIFICATION_POLICY_REMOVE,
                        )
                        if (total != null && total > 0) updateEstimatedNetworkBytes(params, total, 0)
                        updateTransferredNetworkBytes(params, bytes, 0)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "download_job")
                EpisodeDownloader.Outcome.RETRY
            }
            running.remove(params.jobId, state)
            when {
                // Stopped from the Task Manager: treat it like the Cancel button.
                state.stoppedByUser -> try {
                    container.downloads.delete(episodeId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ErrorReports.handled(e, "download_job")
                }
                // The system already knows; onStopJob answered for us.
                state.stopped -> Unit
                else -> jobFinished(params, outcome == EpisodeDownloader.Outcome.RETRY)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val state = running[params.jobId] ?: return false
        val reason = params.stopReason
        state.stoppedByUser = reason == JobParameters.STOP_REASON_USER
        state.stopped = true
        Sentry.addBreadcrumb("Download job for episode ${state.episodeId} stopped (reason $reason)")
        // Run again later unless the user or the app called it off.
        return reason != JobParameters.STOP_REASON_USER && reason != JobParameters.STOP_REASON_CANCELLED_BY_APP
    }

    override fun onDestroy() {
        // Let transfers save their progress and wind down on their own.
        running.values.forEach { it.stopped = true }
        super.onDestroy()
    }
}
