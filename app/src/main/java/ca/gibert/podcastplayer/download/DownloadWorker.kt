package ca.gibert.podcastplayer.download

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import ca.gibert.podcastplayer.PodcastPlayerApp
import ca.gibert.podcastplayer.data.HttpStatusException
import ca.gibert.podcastplayer.data.db.DownloadEntity
import ca.gibert.podcastplayer.data.db.DownloadStatus
import ca.gibert.podcastplayer.monitoring.ErrorReports
import io.sentry.Sentry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.FileOutputStream
import java.io.IOException

/**
 * Downloads one episode with resume support (HTTP Range + If-Range on the
 * stored ETag) into a `.part` file, renamed on completion.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val container = (context.applicationContext as PodcastPlayerApp).container
    private val dao = container.db.downloadDao()

    override suspend fun doWork(): Result {
        val episodeId = inputData.getLong(KEY_EPISODE_ID, -1)
        if (episodeId < 0) return Result.failure()

        return concurrency.withPermit {
            try {
                download(episodeId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // Network trouble is expected and retried; only report once the retries run out.
                onError(episodeId, e, reportOnGiveUp = true)
            } catch (e: Exception) {
                // Unexpected: report right away.
                ErrorReports.handled(e, "download", url = enclosureUrl(episodeId))
                onError(episodeId, e, reportOnGiveUp = false)
            }
        }
    }

    private suspend fun download(episodeId: Long): Result = withContext(Dispatchers.IO) {
        val episode = container.db.episodeDao().get(episodeId) ?: return@withContext Result.failure()
        // Cancelled or deleted while waiting.
        val record = dao.get(episodeId) ?: return@withContext Result.success()

        val title = episode.title
        trySetForeground(title, 0, null)
        dao.setStatus(episodeId, DownloadStatus.RUNNING, null)

        val target = container.downloads.targetFile(episode)
        val part = container.downloads.partFile(target)
        var offset = if (part.exists()) part.length() else 0L

        val request = Request.Builder().url(episode.enclosureUrl).apply {
            if (offset > 0) {
                header("Range", "bytes=$offset-")
                record.etag?.let { header("If-Range", it) }
            }
        }.build()

        container.downloadClient.newCall(request).execute().use { response ->
            when {
                response.code == 416 -> {
                    // Range not satisfiable: start over next attempt.
                    part.delete()
                    throw IOException("Range not satisfiable")
                }
                !response.isSuccessful -> throw HttpStatusException(response.code)
                response.code != 206 -> offset = 0L // Server ignored the range or the file changed.
            }
            val body = response.body ?: throw IOException("Empty body")
            val total = when (response.code) {
                206 -> response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                else -> body.contentLength().takeIf { it > 0 }
            } ?: episode.enclosureLength
            val etag = response.header("ETag")
            dao.upsert(record.copy(status = DownloadStatus.RUNNING, etag = etag, totalBytes = total, bytesDownloaded = offset))

            var written = offset
            var lastUpdate = 0L
            FileOutputStream(part, offset > 0).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (isStopped) return@withContext Result.retry()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        written += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUpdate > PROGRESS_INTERVAL_MS) {
                            lastUpdate = now
                            dao.setProgress(episodeId, written, total)
                            setProgress(workDataOf(KEY_BYTES to written, KEY_TOTAL to (total ?: -1L)))
                            trySetForeground(title, written, total)
                        }
                    }
                }
            }
            if (total != null && written < total) throw IOException("Incomplete download ($written of $total)")
        }

        // Deleted while finishing? Then throw the file away.
        if (dao.get(episodeId) == null) {
            part.delete()
            return@withContext Result.success()
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IOException("Could not move download into place")
        dao.upsert(
            DownloadEntity(
                episodeId = episodeId,
                status = DownloadStatus.DONE,
                localPath = target.absolutePath,
                bytesDownloaded = target.length(),
                totalBytes = target.length(),
                etag = null,
                attempts = 0,
                completedAt = System.currentTimeMillis(),
            ),
        )
        Result.success()
    }

    private suspend fun onError(episodeId: Long, e: Exception, reportOnGiveUp: Boolean): Result {
        val record = dao.get(episodeId) ?: return Result.success()
        val attempts = record.attempts + 1
        return if (attempts < MAX_ATTEMPTS) {
            dao.upsert(record.copy(status = DownloadStatus.QUEUED, attempts = attempts, errorMessage = e.message))
            Result.retry()
        } else {
            dao.upsert(record.copy(status = DownloadStatus.FAILED, attempts = attempts, errorMessage = e.message ?: "Download failed"))
            if (reportOnGiveUp) {
                ErrorReports.handled(e, "download", url = enclosureUrl(episodeId), tags = mapOf("gave_up" to "true"))
            }
            Result.failure()
        }
    }

    /** Best-effort lookup for error reports; never throws (except cancellation). */
    private suspend fun enclosureUrl(episodeId: Long): String? =
        try {
            container.db.episodeDao().get(episodeId)?.enclosureUrl
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private suspend fun trySetForeground(title: String, bytes: Long, total: Long?) {
        try {
            setForeground(createForegroundInfo(title, bytes, total))
        } catch (_: IllegalStateException) {
            // Android 12+ refuses foreground starts from the background; the
            // work still runs, just without the ongoing notification.
            Sentry.addBreadcrumb("Download ran without foreground notification")
        }
    }

    private fun createForegroundInfo(title: String, bytes: Long, total: Long?): ForegroundInfo {
        val notification = container.notifier.downloadProgress(title, bytes, total, id)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId(), notification)
        }
    }

    private fun notificationId(): Int =
        NOTIFICATION_ID_BASE + (inputData.getLong(KEY_EPISODE_ID, 0) % 100_000).toInt()

    override suspend fun getForegroundInfo(): ForegroundInfo = createForegroundInfo("Downloading", 0, null)

    companion object {
        const val KEY_EPISODE_ID = "episodeId"
        const val KEY_BYTES = "bytes"
        const val KEY_TOTAL = "total"
        private const val MAX_ATTEMPTS = 3
        private const val PROGRESS_INTERVAL_MS = 750L
        private const val NOTIFICATION_ID_BASE = 10_000
        private val concurrency = Semaphore(2)
    }
}
