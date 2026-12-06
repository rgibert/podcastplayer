package ca.gibert.podcastplayer.download

import android.os.SystemClock
import ca.gibert.podcastplayer.AppContainer
import ca.gibert.podcastplayer.data.HttpStatusException
import ca.gibert.podcastplayer.data.db.DownloadEntity
import ca.gibert.podcastplayer.data.db.DownloadStatus
import ca.gibert.podcastplayer.monitoring.ErrorReports
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.FileOutputStream
import java.io.IOException

typealias ProgressListener = suspend (title: String, bytes: Long, total: Long?) -> Unit

/**
 * Downloads one episode with resume support (HTTP Range + If-Range on the
 * stored ETag) into a `.part` file, renamed on completion.
 *
 * Shared by both ways a download runs: [DownloadWorker] (WorkManager) and
 * [DownloadJobService] (user-initiated data transfer jobs on Android 14+).
 * Neither starts a foreground service.
 */
class EpisodeDownloader(private val container: AppContainer) {

    enum class Outcome { SUCCESS, RETRY, FAILURE }

    private val dao = container.db.downloadDao()

    /**
     * [progress] is called with the episode title before the transfer starts
     * and then periodically while it runs.
     */
    suspend fun run(episodeId: Long, isStopped: () -> Boolean, progress: ProgressListener): Outcome =
        concurrency.withPermit {
            try {
                download(episodeId, isStopped, progress)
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

    private suspend fun download(episodeId: Long, isStopped: () -> Boolean, progress: ProgressListener): Outcome =
        withContext(Dispatchers.IO) {
            val episode = container.db.episodeDao().get(episodeId) ?: return@withContext Outcome.FAILURE
            // Cancelled or deleted while waiting.
            val record = dao.get(episodeId) ?: return@withContext Outcome.SUCCESS

            val title = episode.title
            progress(title, 0, null)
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
                            if (isStopped()) {
                                // Keep what we have; the next run resumes from here.
                                dao.setProgress(episodeId, written, total)
                                dao.setStatus(episodeId, DownloadStatus.QUEUED, null)
                                return@withContext Outcome.RETRY
                            }
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            written += n
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastUpdate > PROGRESS_INTERVAL_MS) {
                                lastUpdate = now
                                dao.setProgress(episodeId, written, total)
                                progress(title, written, total)
                            }
                        }
                    }
                }
                if (total != null && written < total) throw IOException("Incomplete download ($written of $total)")
            }

            // Deleted while finishing? Then throw the file away.
            if (dao.get(episodeId) == null) {
                part.delete()
                return@withContext Outcome.SUCCESS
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
            // Queues the ad check when the podcast skips ads.
            container.adSkipRepository.onDownloaded(episodeId)
            Outcome.SUCCESS
        }

    private suspend fun onError(episodeId: Long, e: Exception, reportOnGiveUp: Boolean): Outcome {
        val record = dao.get(episodeId) ?: return Outcome.SUCCESS
        val attempts = record.attempts + 1
        return if (attempts < MAX_ATTEMPTS) {
            dao.upsert(record.copy(status = DownloadStatus.QUEUED, attempts = attempts, errorMessage = e.message))
            Outcome.RETRY
        } else {
            dao.upsert(record.copy(status = DownloadStatus.FAILED, attempts = attempts, errorMessage = e.message ?: "Download failed"))
            if (reportOnGiveUp) {
                ErrorReports.handled(e, "download", url = enclosureUrl(episodeId), tags = mapOf("gave_up" to "true"))
            }
            Outcome.FAILURE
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

    companion object {
        private const val MAX_ATTEMPTS = 3
        private const val PROGRESS_INTERVAL_MS = 750L

        /** At most two transfers at once, whichever path started them. */
        private val concurrency = Semaphore(2)

        /** One notification per episode, shared by both paths. */
        fun notificationId(episodeId: Long): Int = 10_000 + (episodeId % 100_000).toInt()
    }
}
