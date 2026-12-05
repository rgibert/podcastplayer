package ca.gibert.podcastplayer.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ca.gibert.podcastplayer.PodcastPlayerApp
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Runs one sync. Scheduled shortly after local changes (debounced), on app start and from
 * "Sync now"; the periodic feed refresh also syncs inline. Errors were already reported by
 * [SyncEngine]; WorkManager retries with backoff.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as PodcastPlayerApp).container
        return try {
            container.syncEngine.runIfConfigured()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncAuthException) {
            // Retrying won't fix a wrong password; the settings screen shows the error.
            Result.failure()
        } catch (e: Exception) {
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val NAME = "sync"
        private const val MAX_ATTEMPTS = 5

        /** Delay after a local change, so a burst of changes becomes one upload. */
        const val DEBOUNCE_SEC = 30L

        /**
         * Enqueues a sync after [delaySec]. A debounced request (delay > 0) keeps one that is already
         * waiting or running, since that run reads the outbox when it starts; an immediate one
         * ("Sync now") replaces it.
         */
        fun enqueue(context: Context, delaySec: Long = 0) {
            val policy = if (delaySec > 0) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInitialDelay(delaySec, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, policy, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
