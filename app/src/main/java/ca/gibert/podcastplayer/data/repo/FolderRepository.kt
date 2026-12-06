package ca.gibert.podcastplayer.data.repo

import androidx.room.withTransaction
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.FolderEntity
import ca.gibert.podcastplayer.data.db.LibraryOrderEntity
import ca.gibert.podcastplayer.data.db.PodcastFolderEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Folders group podcasts in the library. Each podcast is in at most one folder.
 * Also keeps the library's custom (drag to reorder) order, because moving a show between
 * folders resets its place in that order: it shows first at its new level.
 */
class FolderRepository(
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val folders = db.folderDao()
    private val orders = db.libraryOrderDao()

    val all: Flow<List<FolderEntity>> = folders.observeAll()

    /** Custom order of library tiles, by tile key (see [Library.podcastKey], [Library.folderKey]). */
    val order: Flow<Map<String, Int>> = orders.observeAll().map { rows -> rows.associate { it.itemKey to it.position } }

    /**
     * Saves the order of one level of the library after a drag: [orderedKeys] are the tile
     * keys of the top level, or of the shows in one folder. [seed], when given, is written
     * first: the whole library's current layout, used when switching to the custom order.
     */
    suspend fun reorder(orderedKeys: List<String>, seed: Map<String, Int>? = null) = db.withTransaction {
        if (seed != null) orders.upsertAll(seed.map { (key, pos) -> LibraryOrderEntity(key, pos) })
        orders.upsertAll(orderedKeys.mapIndexed { i, key -> LibraryOrderEntity(key, i) })
    }

    private suspend fun forgetOrder(podcastIds: Collection<Long>) {
        if (podcastIds.isNotEmpty()) orders.delete(podcastIds.map(Library::podcastKey))
    }

    fun folder(id: Long): Flow<FolderEntity?> = folders.observe(id)

    fun folderIdFor(podcastId: Long): Flow<Long?> = folders.observeFolderIdFor(podcastId)

    suspend fun podcastIdsIn(folderId: Long): List<Long> = folders.podcastIdsIn(folderId)

    /** Creates a folder holding [podcastIds], moving them out of any other folder. */
    suspend fun create(name: String, color: Int, podcastIds: Collection<Long>): Long =
        db.withTransaction {
            val id = folders.insert(FolderEntity(name = name.trim(), color = color, createdAt = clock()))
            folders.setMemberships(podcastIds.map { PodcastFolderEntity(it, id) })
            forgetOrder(podcastIds)
            id
        }

    /** Renames/recolours a folder and makes [podcastIds] its exact membership. */
    suspend fun update(id: Long, name: String, color: Int, podcastIds: Collection<Long>) =
        db.withTransaction {
            val existing = folders.get(id) ?: return@withTransaction
            folders.update(existing.copy(name = name.trim(), color = color))
            val before = folders.podcastIdsIn(id)
            val removed = before.filterNot { it in podcastIds }
            if (removed.isNotEmpty()) folders.removeMemberships(removed)
            folders.setMemberships(podcastIds.map { PodcastFolderEntity(it, id) })
            forgetOrder(removed + podcastIds.filterNot { it in before })
        }

    /** Deletes the folder; its podcasts go back to the top level of the library. */
    suspend fun delete(id: Long) = db.withTransaction {
        forgetOrder(folders.podcastIdsIn(id))
        orders.delete(listOf(Library.folderKey(id)))
        folders.delete(id)
    }

    /** Moves one podcast into [folderId], or out of any folder when null. */
    suspend fun move(podcastId: Long, folderId: Long?) = db.withTransaction {
        if (folders.folderIdFor(podcastId) == folderId) return@withTransaction
        if (folderId == null) {
            folders.removeMemberships(listOf(podcastId))
        } else {
            folders.setMemberships(listOf(PodcastFolderEntity(podcastId, folderId)))
        }
        forgetOrder(listOf(podcastId))
    }
}
