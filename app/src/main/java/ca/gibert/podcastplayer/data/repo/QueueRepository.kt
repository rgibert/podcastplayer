package ca.gibert.podcastplayer.data.repo

import androidx.room.withTransaction
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast
import ca.gibert.podcastplayer.data.db.QueueItemEntity
import kotlinx.coroutines.flow.Flow

/**
 * Up Next. The queue holds upcoming episodes only; the episode that is
 * currently playing is never in it. Positions are doubles so inserting at the
 * top or bottom never renumbers existing rows; a reorder rewrites them all.
 */
class QueueRepository(private val db: AppDatabase) {
    private val dao = db.queueDao()

    val queue: Flow<List<EpisodeWithPodcast>> = dao.observeQueue()
    val queuedIds: Flow<List<Long>> = dao.observeIds()

    suspend fun playNext(episodeIds: List<Long>) = db.withTransaction {
        // Insert in reverse so the first id ends up on top.
        var top = dao.minPosition() ?: 0.0
        for (id in episodeIds.asReversed()) {
            dao.remove(id)
            top -= 1.0
            dao.upsert(QueueItemEntity(id, top))
        }
    }

    suspend fun playLast(episodeIds: List<Long>) = db.withTransaction {
        var bottom = dao.maxPosition() ?: 0.0
        for (id in episodeIds) {
            dao.remove(id)
            bottom += 1.0
            dao.upsert(QueueItemEntity(id, bottom))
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
