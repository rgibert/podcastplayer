package ca.gibert.podcastplayer.download

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.room.withTransaction
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.DownloadEntity
import ca.gibert.podcastplayer.data.db.DownloadStatus
import ca.gibert.podcastplayer.data.db.EpisodeEntity
import ca.gibert.podcastplayer.data.settings.AutoDelete
import ca.gibert.podcastplayer.data.settings.SettingsStore
import io.sentry.Sentry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Custom episode downloader front end. State lives in the Room `downloads`
 * table so the UI just observes the database. Each episode runs one of two ways:
 *
 * - On Android 14+, a download the user asked for is a user-initiated data
 *   transfer job ([DownloadJobService], job id [jobId]).
 * - Everything else (older Android, automatic downloads, and any job the
 *   system won't schedule, e.g. because the app isn't visible) is a unique
 *   WorkManager job ("download-<episodeId>") running [DownloadWorker].
 *
 * Neither path uses a foreground service.
 */
class Downloads(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsStore,
) {
    private val dao = db.downloadDao()
    private val workManager get() = WorkManager.getInstance(context)

    val totalBytes = dao.observeTotalBytes()

    fun directory(): File = File(context.filesDir, "episodes").apply { mkdirs() }

    fun targetFile(episode: EpisodeEntity): File = File(directory(), "${episode.id}.${extensionFor(episode)}")

    fun partFile(target: File): File = File(target.path + ".part")

    /**
     * Queues a download. Manual downloads only need a connection (the user
     * asked for it explicitly); automatic ones honour the Wi-Fi and charging
     * settings, and never replace a download that is already waiting.
     */
    suspend fun enqueue(episodeIds: List<Long>, automatic: Boolean = false) {
        val s = settings.current()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (automatic && s.wifiOnlyDownloads) NetworkType.UNMETERED else NetworkType.CONNECTED,
            )
            .setRequiresCharging(automatic && s.chargingOnlyDownloads)
            .setRequiresStorageNotLow(true)
            .build()

        for (id in episodeIds) {
            val existing = dao.get(id)
            if (shouldSkip(existing?.status, automatic)) continue
            fun queued(workId: String) = DownloadEntity(
                episodeId = id,
                status = DownloadStatus.QUEUED,
                localPath = null,
                bytesDownloaded = existing?.bytesDownloaded ?: 0,
                totalBytes = existing?.totalBytes,
                etag = existing?.etag,
                workId = workId,
            )

            // Android 14+: downloads the user asked for run as user-initiated jobs.
            if (!automatic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // The record must exist before the job can start.
                dao.upsert(queued("job:${jobId(id)}"))
                workManager.cancelUniqueWork(workName(id))
                if (scheduleUserInitiated(id)) continue
                // Not allowed right now: run it as ordinary work instead.
            }

            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(DownloadWorker.KEY_EPISODE_ID to id))
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(TAG)
                .build()
            dao.upsert(queued(request.id.toString()))
            cancelJob(id)
            workManager.enqueueUniqueWork(workName(id), ExistingWorkPolicy.REPLACE, request)
        }
    }

    /**
     * Schedules a user-initiated data transfer job. Returns false when the
     * system refuses, which it does when the app isn't visible to the user.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun scheduleUserInitiated(episodeId: Long): Boolean {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        val job = JobInfo.Builder(jobId(episodeId), ComponentName(context, DownloadJobService::class.java))
            .setUserInitiated(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setPersisted(true)
            .setExtras(PersistableBundle().apply { putLong(KEY_EPISODE_ID, episodeId) })
            .build()
        val scheduled = try {
            scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
        } catch (e: RuntimeException) {
            // IllegalStateException/SecurityException when not allowed right now.
            Sentry.addBreadcrumb("User-initiated download job refused: ${e.javaClass.simpleName}")
            false
        }
        if (!scheduled) Sentry.addBreadcrumb("Download for episode $episodeId falls back to WorkManager")
        return scheduled
    }

    private fun cancelJob(episodeId: Long) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.getSystemService(JobScheduler::class.java)?.cancel(jobId(episodeId))
        }
    }

    suspend fun cancel(episodeId: Long) = delete(episodeId)

    /** Stops any transfer and removes the file (or partial file) and the download record. */
    suspend fun delete(episodeId: Long) {
        workManager.cancelUniqueWork(workName(episodeId))
        cancelJob(episodeId)
        withContext(Dispatchers.IO) {
            val prefix = "$episodeId."
            directory().listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
        }
        dao.delete(episodeId)
    }

    /**
     * Batch version of [delete] for bulk actions (archiving or marking hundreds of episodes).
     * Only episodes that actually have a download are touched, the folder is listed once, and
     * the rows go in one transaction: deleting them one by one invalidated every open episode
     * list once per episode, and the re-queries starved the screen navigated back to.
     */
    suspend fun deleteAll(episodeIds: List<Long>) {
        val ids = episodeIds.distinct().chunked(SQL_BATCH).flatMap { dao.existing(it) }
        if (ids.isEmpty()) return
        ids.forEach {
            workManager.cancelUniqueWork(workName(it))
            cancelJob(it)
        }
        val idSet = ids.toSet()
        withContext(Dispatchers.IO) {
            directory().listFiles()
                ?.filter { it.name.substringBefore('.').toLongOrNull() in idSet }
                ?.forEach { it.delete() }
        }
        db.withTransaction { ids.chunked(SQL_BATCH).forEach { dao.deleteAll(it) } }
    }

    suspend fun deleteAllPlayed() = deleteAll(dao.playedCompleted())

    /** Applies the auto-delete setting to played downloads. */
    suspend fun cleanupPlayed(now: Long = System.currentTimeMillis()) {
        val after = settings.current().autoDelete.afterMs ?: return
        deleteAll(db.episodeDao().playedDownloadedBefore(now - after))
    }

    /** Called when episodes are marked played; handles "delete immediately". */
    suspend fun onPlayed(episodeIds: List<Long>) {
        if (settings.current().autoDelete == AutoDelete.IMMEDIATELY) deleteAll(episodeIds)
    }

    private fun extensionFor(e: EpisodeEntity): String {
        val fromType = e.enclosureType?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        if (!fromType.isNullOrBlank()) return fromType
        val path = e.enclosureUrl.substringBefore('?').substringAfterLast('/')
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext.takeIf { it.length in 2..4 && it.all(Char::isLetterOrDigit) } ?: "mp3"
    }

    companion object {
        const val TAG = "download"
        const val KEY_EPISODE_ID = "episodeId"

        /**
         * Download jobs use ids from here up; WorkManager is configured to keep
         * its own JobScheduler ids below this (see PodcastPlayerApp).
         */
        const val JOB_ID_BASE = 1_000_000_000

        fun jobId(episodeId: Long): Int = JOB_ID_BASE + (episodeId % JOB_ID_BASE).toInt()

        /** Stays under SQLite's 999 bound-parameter limit on older Android versions. */
        private const val SQL_BATCH = 500

        /**
         * Done and running downloads are never restarted. An automatic request
         * also leaves a queued one alone, so it can't swap a manual download's
         * looser constraints for the Wi-Fi/charging ones.
         */
        fun shouldSkip(status: DownloadStatus?, automatic: Boolean): Boolean = when (status) {
            DownloadStatus.DONE, DownloadStatus.RUNNING -> true
            DownloadStatus.QUEUED -> automatic
            DownloadStatus.FAILED, DownloadStatus.CANCELLED, null -> false
        }

        fun workName(episodeId: Long) = "download-$episodeId"
    }
}
