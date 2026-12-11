package ca.gibert.podcastplayer.data.repo

import androidx.room.withTransaction
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.db.QueueItemEntity
import ca.gibert.podcastplayer.monitoring.ErrorReports
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow

/**
 * Up Next. The queue holds upcoming episodes only; the episode that is
 * currently playing is never in it. Positions are doubles so inserting at the
 * top or bottom never renumbers existing rows; a reorder rewrites them all.
 *
 * [onAdded] hears about episodes that were not in the queue before a
 * play next / play last (moving one that is already queued doesn't count);
 * the app uses it to download them.
 */
class QueueRepository(
    private val db: AppDatabase,
    private val onAdded: suspend (List<Long>) -> Unit = {},
) {
    private val dao = db.queueDao()

    val queue: Flow<List<EpisodeWithPodcast>> = dao.observeQueue()
    val queuedIds: Flow<List<Long>> = dao.observeIds()

    suspend fun playNext(episodeIds: List<Long>) {
        val added = db.withTransaction {
            val before = queuedNow()
            // Insert in reverse so the first id ends up on top.
            var top = dao.minPosition() ?: 0.0
            for (id in episodeIds.asReversed()) {
                dao.remove(id)
                top -= 1.0
                dao.upsert(QueueItemEntity(id, top))
            }
            episodeIds.filter { it !in before }.distinct()
        }
        notifyAdded(added)
    }

    suspend fun playLast(episodeIds: List<Long>) {
        val added = db.withTransaction {
            val before = queuedNow()
            var bottom = dao.maxPosition() ?: 0.0
            for (id in episodeIds) {
                dao.remove(id)
                bottom += 1.0
                dao.upsert(QueueItemEntity(id, bottom))
            }
            episodeIds.filter { it !in before }.distinct()
        }
        notifyAdded(added)
    }

    /**
     * Takes [episodeId] out of the queue to play it now. When it was queued (played from Up
     * Next) and [interrupted] was loaded and isn't finished, [interrupted] goes on top of the
     * queue so it isn't lost. Returns whether [episodeId] was queued.
     */
    suspend fun takeForPlayback(episodeId: Long, interrupted: Long?): Boolean = db.withTransaction {
        val wasQueued = episodeId in queuedNow()
        dao.remove(episodeId)
        if (wasQueued && interrupted != null && interrupted != episodeId &&
            db.episodeDao().get(interrupted)?.let { it.playedState != PlayedState.PLAYED } == true
        ) {
            dao.remove(interrupted)
            dao.upsert(QueueItemEntity(interrupted, (dao.minPosition() ?: 0.0) - 1.0))
        }
        wasQueued
    }

    private suspend fun queuedNow(): Set<Long> = dao.getAll().mapTo(HashSet()) { it.episodeId }

    /** The queue change has already been saved; a failure here must not undo it. */
    private suspend fun notifyAdded(ids: List<Long>) {
        if (ids.isEmpty()) return
        try {
            onAdded(ids)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ErrorReports.handled(e, "queue_auto_download")
        }
    }

    suspend fun remove(episodeId: Long) = dao.remove(episodeId)

    suspend fun removeAll(episodeIds: List<Long>) = db.withTransaction {
        episodeIds.forEach { dao.remove(it) }
    }

    suspend fun clear() = dao.clear()

    /** Persists a full new order (after a drag). */
    suspend fun reorder(orderedIds: List<Long>) = db.withTransaction {
        dao.upsertAll(orderedIds.mapIndexed { i, id -> QueueItemEntity(id, i.toDouble()) })
    }

    /** Removes and returns the first queued episode id, or null when empty. */
    suspend fun pop(): Long? = db.withTransaction {
        val first = dao.getAll().firstOrNull() ?: return@withTransaction null
        dao.remove(first.episodeId)
        first.episodeId
    }
}
