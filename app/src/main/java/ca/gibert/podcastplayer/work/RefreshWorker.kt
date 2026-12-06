package ca.gibert.podcastplayer.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.PodcastPlayerApp
import ca.gibert.podcastplayer.sync.SyncWorker
import io.sentry.Sentry
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Periodic feed refresh + auto-download/queue + played-download cleanup. */
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as PodcastPlayerApp).container
        return try {
            container.podcasts.refreshAll(notify = true)
            // Link new episodes to their videos on the shows' YouTube channels (reports its own errors).
            container.youtube.matchAllChannels()
            // Catch up on ad checks that should have run (interrupted, or a fingerprint format change).
            try {
                container.adSkipRepository.checkAllDownloaded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "ad_analysis", network = false, tags = mapOf("part" to "catch_up"))
            }
            // Sync after the refresh, so remote actions can match the episodes it just added.
            if (container.syncPrefs.isSyncEnabled) {
                try {
                    container.syncEngine.runIfConfigured()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Already reported by SyncEngine; retry the sync on its own rather than the whole refresh.
                    SyncWorker.enqueue(applicationContext, SyncWorker.DEBOUNCE_SEC)
                }
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Sentry.captureException(e)
            Result.retry()
        }
    }

    companion object {
        private const val NAME = "feed-refresh"

        /** (Re)schedules the periodic refresh; UPDATE keeps the timing when nothing changed. */
        fun schedule(context: Context, intervalHours: Int) {
            val request = PeriodicWorkRequestBuilder<RefreshWorker>(intervalHours.toLong(), TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
