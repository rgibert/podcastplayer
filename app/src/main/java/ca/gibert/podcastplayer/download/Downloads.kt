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
import ca.gibert.podcastplayer.work.WorkQueue
import io.sentry.Sentry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Custom episode downloader front end. State lives in the Room `downloads`
 * table so the UI just observes the database. Each episode runs one of two ways:
 *
 * - On Android 14+, a download the user asked for is a user-initiated data
 *   transfer job ([DownloadJobService], job id [jobId]).
 * - Everything else (older Android, automatic downloads, and any job the
 *   system won't schedule, e.g. because the app isn't visible) waits in a
 *   lane ([LANE_AUTO] or [LANE_MANUAL]) that one WorkManager job per lane
 *   ([DownloadWorker]) works through.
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
        val lanes = mutableSetOf<String>()
        val todo = episodeIds.distinct()
            .map { id -> id to dao.get(id) }
            .filterNot { (_, existing) -> shouldSkip(existing?.status, automatic) }
        val userInitiated = !automatic && useUserInitiatedJobs(todo.size)
        // Spaced a millisecond apart so the runner takes them in the order given.
        val now = System.currentTimeMillis()
        for ((index, entry) in todo.withIndex()) {
            val (id, existing) = entry
            fun queued(workId: String) = DownloadEntity(
                episodeId = id,
                status = DownloadStatus.QUEUED,
                localPath = null,
                bytesDownloaded = existing?.bytesDownloaded ?: 0,
                totalBytes = existing?.totalBytes,
                etag = existing?.etag,
                workId = workId,
                queuedAt = now + index,
            )

            // Android 14+: downloads the user asked for run as user-initiated jobs.
            if (userInitiated && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // The record must exist before the job can start.
                dao.upsert(queued("job:${jobId(id)}"))
                cancelled -= id
                if (scheduleUserInitiated(id)) continue
                // Not allowed right now: run it as ordinary work instead.
            }

            val lane = if (automatic) LANE_AUTO else LANE_MANUAL
            dao.upsert(queued(lane))
            cancelled -= id
            cancelJob(id)
            lanes += lane
        }
        lanes.forEach { kick(it) }
    }

    /** Makes sure the [lane]'s runner will look at its queue, with the constraints that apply now. */
    private suspend fun kick(lane: String) {
        val automatic = lane == LANE_AUTO
        val s = settings.current()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (automatic && s.wifiOnlyDownloads) NetworkType.UNMETERED else NetworkType.CONNECTED,
            )
            .setRequiresCharging(automatic && s.chargingOnlyDownloads)
            .setRequiresStorageNotLow(true)
            .build()
        WorkQueue.kick(context, runnerName(lane)) {
            OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(DownloadWorker.KEY_LANE to lane))
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(RUNNER_TAG)
                .build()
        }
    }

    /**
     * At app start: moves downloads waiting in the per-episode jobs of earlier builds to the
     * automatic lane, and starts both runners in case anything is waiting.
     */
    suspend fun resumeQueued() {
        workManager.cancelAllWorkByTag(LEGACY_TAG)
        dao.adoptLegacy(LANE_AUTO, listOf(LANE_AUTO, LANE_MANUAL))
        kick(LANE_AUTO)
        kick(LANE_MANUAL)
    }

    /** Downloads cancelled while a runner transfers them; only meaningful in this process. */
    private val cancelled: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    internal fun isCancelled(episodeId: Long) = episodeId in cancelled

    internal fun clearCancelled(episodeId: Long) {
        cancelled -= episodeId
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
        cancelled += episodeId
        cancelJob(episodeId)
        withContext(Dispatchers.IO) {
            val prefix = "$episodeId."
            directory().listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
        }
        dao.delete(episodeId)
    }

    /**
     * Batch version of [delete] for bulk actions (marking hundreds of episodes played, say).
     * Only episodes that actually have a download are touched, the folder is listed once, and
     * the rows go in one transaction: deleting them one by one invalidated every open episode
     * list once per episode, and the re-queries starved the screen navigated back to.
     */
    suspend fun deleteAll(episodeIds: List<Long>) {
        val ids = episodeIds.distinct().chunked(SQL_BATCH).flatMap { dao.existing(it) }
        if (ids.isEmpty()) return
        ids.forEach {
            cancelled += it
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
        const val KEY_EPISODE_ID = "episodeId"

        /** Lanes of queued downloads, each worked through by one [DownloadWorker]; stored in `workId`. */
        const val LANE_AUTO = "auto"
        const val LANE_MANUAL = "manual"

        private const val RUNNER_TAG = "download-runner"

        /** Tag of the per-episode download jobs of earlier builds. */
        private const val LEGACY_TAG = "download"

        fun runnerName(lane: String) = "downloads-$lane"

        /**
         * Download jobs use ids from here up; WorkManager is configured to keep
         * its own JobScheduler ids below this (see PodcastPlayerApp).
         */
        const val JOB_ID_BASE = 1_000_000_000

        fun jobId(episodeId: Long): Int = JOB_ID_BASE + (episodeId % JOB_ID_BASE).toInt()

        /** Stays under SQLite's 999 bound-parameter limit on older Android versions. */
        private const val SQL_BATCH = 500

        /**
         * Most user-initiated jobs one request schedules. Each is its own JobScheduler job and
         * they all run at once; the system also caps an app's scheduled jobs (WorkManager's
         * included) at about 150. Bigger batches, like "Download all" on a long back catalogue,
         * wait in the manual lane instead, which takes them two at a time.
         */
        const val MAX_USER_INITIATED = 10

        fun useUserInitiatedJobs(count: Int): Boolean = count <= MAX_USER_INITIATED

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
    }
}
