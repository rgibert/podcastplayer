package ca.gibert.podcastplayer.data.repo

import androidx.room.withTransaction
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.FolderEntity
import ca.gibert.podcastplayer.data.db.PodcastFolderEntity
import kotlinx.coroutines.flow.Flow

/** Folders group podcasts in the library. Each podcast is in at most one folder. */
class FolderRepository(
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val folders = db.folderDao()

    val all: Flow<List<FolderEntity>> = folders.observeAll()

    fun folder(id: Long): Flow<FolderEntity?> = folders.observe(id)

    fun folderIdFor(podcastId: Long): Flow<Long?> = folders.observeFolderIdFor(podcastId)

    suspend fun podcastIdsIn(folderId: Long): List<Long> = folders.podcastIdsIn(folderId)

    /** Creates a folder holding [podcastIds], moving them out of any other folder. */
    suspend fun create(name: String, color: Int, podcastIds: Collection<Long>): Long =
        db.withTransaction {
            val id = folders.insert(FolderEntity(name = name.trim(), color = color, createdAt = clock()))
            folders.setMemberships(podcastIds.map { PodcastFolderEntity(it, id) })
            id
        }

    /** Renames/recolours a folder and makes [podcastIds] its exact membership. */
    suspend fun update(id: Long, name: String, color: Int, podcastIds: Collection<Long>) =
        db.withTransaction {
            val existing = folders.get(id) ?: return@withTransaction
            folders.update(existing.copy(name = name.trim(), color = color))
            val removed = folders.podcastIdsIn(id).filterNot { it in podcastIds }
            if (removed.isNotEmpty()) folders.removeMemberships(removed)
            folders.setMemberships(podcastIds.map { PodcastFolderEntity(it, id) })
        }

    /** Deletes the folder; its podcasts go back to the top level of the library. */
    suspend fun delete(id: Long) = folders.delete(id)

    /** Moves one podcast into [folderId], or out of any folder when null. */
    suspend fun move(podcastId: Long, folderId: Long?) {
        if (folderId == null) {
            folders.removeMemberships(listOf(podcastId))
        } else {
            folders.setMemberships(listOf(PodcastFolderEntity(podcastId, folderId)))
        }
    }
}
