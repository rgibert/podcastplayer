package ca.gibert.podcastplayer.download

import android.content.Context
import android.webkit.MimeTypeMap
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Custom episode downloader front end. Each episode is one unique WorkManager
 * job ("download-<episodeId>") running [DownloadWorker]; state lives in the
 * Room `downloads` table so the UI just observes the database.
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
            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(DownloadWorker.KEY_EPISODE_ID to id))
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(TAG)
                .build()
            dao.upsert(
                DownloadEntity(
                    episodeId = id,
                    status = DownloadStatus.QUEUED,
                    localPath = null,
                    bytesDownloaded = existing?.bytesDownloaded ?: 0,
                    totalBytes = existing?.totalBytes,
                    etag = existing?.etag,
                    workId = request.id.toString(),
                ),
            )
            workManager.enqueueUniqueWork(workName(id), ExistingWorkPolicy.REPLACE, request)
        }
    }

    suspend fun cancel(episodeId: Long) {
        workManager.cancelUniqueWork(workName(episodeId))
        delete(episodeId)
    }

    /** Removes the file (or partial file) and the download record. */
    suspend fun delete(episodeId: Long) {
        workManager.cancelUniqueWork(workName(episodeId))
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
        ids.forEach { workManager.cancelUniqueWork(workName(it)) }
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
