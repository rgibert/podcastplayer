package ca.gibert.podcastplayer.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface PodcastDao {
    @Query(
        """
        SELECT p.*, (
            SELECT COUNT(*) FROM episodes e
            WHERE e.podcastId = p.id AND e.playedState != 'PLAYED' AND e.archived = 0
        ) AS unplayedCount, pf.folderId AS folderId
        FROM podcasts p
        LEFT JOIN podcast_folders pf ON pf.podcastId = p.id
        """,
    )
    fun observeAllWithCounts(): Flow<List<PodcastWithCounts>>

    @Query("SELECT * FROM podcasts")
    suspend fun getAll(): List<PodcastEntity>

    @Query("SELECT * FROM podcasts WHERE id = :id")
    fun observe(id: Long): Flow<PodcastEntity?>

    @Query("SELECT * FROM podcasts WHERE id = :id")
    suspend fun get(id: Long): PodcastEntity?

    @Query("SELECT * FROM podcasts WHERE feedUrl = :feedUrl")
    suspend fun getByFeedUrl(feedUrl: String): PodcastEntity?

    @Query("SELECT id FROM podcasts WHERE feedUrl = :feedUrl")
    fun observeIdByFeedUrl(feedUrl: String): Flow<Long?>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(podcast: PodcastEntity): Long

    @Update
    suspend fun update(podcast: PodcastEntity)

    @Query("DELETE FROM podcasts WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM podcast_settings WHERE podcastId = :podcastId")
    fun observeSettings(podcastId: Long): Flow<PodcastSettingsEntity?>

    @Query("SELECT * FROM podcast_settings WHERE podcastId = :podcastId")
    suspend fun getSettings(podcastId: Long): PodcastSettingsEntity?

    @Upsert
    suspend fun upsertSettings(settings: PodcastSettingsEntity)
}

@Dao
interface EpisodeDao {
    @Transaction
    @Query("SELECT * FROM episodes WHERE podcastId = :podcastId ORDER BY pubDate DESC")
    fun observeForPodcast(podcastId: Long): Flow<List<EpisodeWithPodcast>>

    @Transaction
    @Query("SELECT * FROM episodes WHERE id = :id")
    fun observeWithPodcast(id: Long): Flow<EpisodeWithPodcast?>

    @Transaction
    @Query("SELECT * FROM episodes WHERE id = :id")
    suspend fun getWithPodcast(id: Long): EpisodeWithPodcast?

    @Query("SELECT * FROM episodes WHERE id = :id")
    suspend fun get(id: Long): EpisodeEntity?

    @Query("SELECT * FROM episodes WHERE id IN (:ids)")
    suspend fun getAll(ids: List<Long>): List<EpisodeEntity>

    @Transaction
    @Query(
        """
        SELECT * FROM episodes
        WHERE playedState != 'PLAYED' AND archived = 0 AND pubDate >= :since
        ORDER BY pubDate DESC
        """,
    )
    fun observeNewReleases(since: Long): Flow<List<EpisodeWithPodcast>>

    @Transaction
    @Query("SELECT * FROM episodes WHERE playedState = 'IN_PROGRESS' AND archived = 0 ORDER BY lastPlayedAt DESC")
    fun observeInProgress(): Flow<List<EpisodeWithPodcast>>

    @Transaction
    @Query(
        """
        SELECT e.* FROM episodes e
        INNER JOIN downloads d ON d.episodeId = e.id
        ORDER BY CASE WHEN d.status = 'DONE' THEN 1 ELSE 0 END, d.completedAt DESC, e.pubDate DESC
        """,
    )
    fun observeDownloads(): Flow<List<EpisodeWithPodcast>>

    @Query("SELECT id FROM episodes WHERE podcastId = :podcastId")
    suspend fun idsForPodcast(podcastId: Long): List<Long>

    @Query("SELECT guid FROM episodes WHERE podcastId = :podcastId")
    suspend fun guidsForPodcast(podcastId: Long): List<String>

    @Query("SELECT enclosureUrl FROM episodes WHERE podcastId = :podcastId")
    suspend fun enclosureUrlsForPodcast(podcastId: Long): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(episodes: List<EpisodeEntity>): List<Long>

    @Query(
        """
        UPDATE episodes SET title = :title, description = :description, durationSec = :durationSec,
            enclosureUrl = :enclosureUrl, enclosureType = :enclosureType,
            enclosureLength = :enclosureLength, imageUrl = :imageUrl
        WHERE podcastId = :podcastId AND guid = :guid
        """,
    )
    suspend fun updateMetadata(
        podcastId: Long,
        guid: String,
        title: String,
        description: String?,
        durationSec: Long?,
        enclosureUrl: String,
        enclosureType: String?,
        enclosureLength: Long?,
        imageUrl: String?,
    )

    @Query("UPDATE episodes SET positionMs = :positionMs, playedState = :state, lastPlayedAt = :now WHERE id = :id")
    suspend fun updateProgress(id: Long, positionMs: Long, state: PlayedState, now: Long)

    @Query("UPDATE episodes SET durationSec = :durationSec WHERE id = :id AND (durationSec IS NULL OR durationSec = 0)")
    suspend fun fillDuration(id: Long, durationSec: Long)

    @Query("UPDATE episodes SET playedState = 'PLAYED', positionMs = 0, playedAt = :now WHERE id IN (:ids)")
    suspend fun markPlayed(ids: List<Long>, now: Long)

    @Query("UPDATE episodes SET playedState = 'UNPLAYED', positionMs = 0, playedAt = NULL WHERE id IN (:ids)")
    suspend fun markUnplayed(ids: List<Long>)

    @Query("UPDATE episodes SET archived = :archived WHERE id IN (:ids)")
    suspend fun setArchived(ids: List<Long>, archived: Boolean)

    @Query(
        """
        SELECT e.id FROM episodes e INNER JOIN downloads d ON d.episodeId = e.id
        WHERE d.status = 'DONE' AND e.playedState = 'PLAYED' AND e.playedAt IS NOT NULL AND e.playedAt <= :before
        """,
    )
    suspend fun playedDownloadedBefore(before: Long): List<Long>
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads WHERE episodeId = :episodeId")
    suspend fun get(episodeId: Long): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE episodeId = :episodeId")
    fun observe(episodeId: Long): Flow<DownloadEntity?>

    @Upsert
    suspend fun upsert(download: DownloadEntity)

    @Query("UPDATE downloads SET status = :status, errorMessage = :error WHERE episodeId = :episodeId")
    suspend fun setStatus(episodeId: Long, status: DownloadStatus, error: String?)

    @Query("UPDATE downloads SET bytesDownloaded = :bytes, totalBytes = :total WHERE episodeId = :episodeId")
    suspend fun setProgress(episodeId: Long, bytes: Long, total: Long?)

    @Query("DELETE FROM downloads WHERE episodeId = :episodeId")
    suspend fun delete(episodeId: Long)

    @Query("SELECT * FROM downloads WHERE status = 'DONE'")
    suspend fun completed(): List<DownloadEntity>

    @Query("SELECT COALESCE(SUM(bytesDownloaded), 0) FROM downloads WHERE status = 'DONE'")
    fun observeTotalBytes(): Flow<Long>

    @Query("SELECT d.episodeId FROM downloads d INNER JOIN episodes e ON e.id = d.episodeId WHERE d.status = 'DONE' AND e.playedState = 'PLAYED'")
    suspend fun playedCompleted(): List<Long>
}

@Dao
interface QueueDao {
    @Transaction
    @Query("SELECT e.* FROM episodes e INNER JOIN queue q ON q.episodeId = e.id ORDER BY q.position")
    fun observeQueue(): Flow<List<EpisodeWithPodcast>>

    @Query("SELECT * FROM queue ORDER BY position")
    suspend fun getAll(): List<QueueItemEntity>

    @Query("SELECT episodeId FROM queue")
    fun observeIds(): Flow<List<Long>>

    @Query("SELECT MIN(position) FROM queue")
    suspend fun minPosition(): Double?

    @Query("SELECT MAX(position) FROM queue")
    suspend fun maxPosition(): Double?

    @Upsert
    suspend fun upsert(item: QueueItemEntity)

    @Upsert
    suspend fun upsertAll(items: List<QueueItemEntity>)

    @Query("DELETE FROM queue WHERE episodeId = :episodeId")
    suspend fun remove(episodeId: Long)

    @Query("DELETE FROM queue")
    suspend fun clear()
}

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE id = :id")
    fun observe(id: Long): Flow<FolderEntity?>

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun get(id: Long): FolderEntity?

    @Insert
    suspend fun insert(folder: FolderEntity): Long

    @Update
    suspend fun update(folder: FolderEntity)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT folderId FROM podcast_folders WHERE podcastId = :podcastId")
    fun observeFolderIdFor(podcastId: Long): Flow<Long?>

    @Query("SELECT podcastId FROM podcast_folders WHERE folderId = :folderId")
    suspend fun podcastIdsIn(folderId: Long): List<Long>

    /** Upsert, so adding a podcast that is already in another folder moves it. */
    @Upsert
    suspend fun setMemberships(rows: List<PodcastFolderEntity>)

    @Query("DELETE FROM podcast_folders WHERE podcastId IN (:podcastIds)")
    suspend fun removeMemberships(podcastIds: List<Long>)
}
