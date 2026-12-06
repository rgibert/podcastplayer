package ca.gibert.podcastplayer.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ca.gibert.podcastplayer.PodcastPlayerApp
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Automatic backup to the file the user chose: daily, and shortly after changes that only the
 * backup file keeps (archived state). Errors were already recorded by [BackupManager].
 */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as PodcastPlayerApp).container
        return try {
            container.backup.backupNow()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            // The grant was revoked; the user has to pick the file again.
            Result.failure()
        } catch (e: Exception) {
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val NAME = "auto-backup"
        private const val SOON_NAME = "auto-backup-soon"
        private const val MAX_ATTEMPTS = 5

        /** Delay after a change, so a burst of changes (a bulk archive, a refresh) becomes one write. */
        const val DEBOUNCE_SEC = 60L

        /**
         * Enqueues a backup [DEBOUNCE_SEC] from now. One already waiting is kept, since it takes
         * its snapshot when it runs. Callers check that auto-backup is on.
         */
        fun enqueueSoon(context: Context) {
            val request = OneTimeWorkRequestBuilder<BackupWorker>()
                .setInitialDelay(DEBOUNCE_SEC, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(SOON_NAME, ExistingWorkPolicy.KEEP, request)
        }

        /** Schedules the daily backup, or cancels it when [enabled] is false. */
        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(NAME)
                wm.cancelUniqueWork(SOON_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<BackupWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
