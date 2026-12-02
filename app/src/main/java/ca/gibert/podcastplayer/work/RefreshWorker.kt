package ca.gibert.podcastplayer.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ca.gibert.podcastplayer.PodcastPlayerApp
import io.sentry.Sentry
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Periodic feed refresh + auto-download/queue + played-download cleanup. */
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as PodcastPlayerApp).container
        return try {
            container.podcasts.refreshAll(notify = true)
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
