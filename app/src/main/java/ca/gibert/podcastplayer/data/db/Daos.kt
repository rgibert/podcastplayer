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
            WHERE e.podcastId = p.id AND e.playedState != 'PLAYED'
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

    /** Settings of podcasts that have a YouTube channel set. */
    @Query("SELECT * FROM podcast_settings WHERE youtubeChannelId IS NOT NULL")
    suspend fun settingsWithYouTubeChannel(): List<PodcastSettingsEntity>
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
        WHERE playedState != 'PLAYED' AND pubDate >= :since
        ORDER BY pubDate DESC
        """,
    )
    fun observeNewReleases(since: Long): Flow<List<EpisodeWithPodcast>>

    @Transaction
    @Query("SELECT * FROM episodes WHERE playedState = 'IN_PROGRESS' ORDER BY lastPlayedAt DESC")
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

    @Query("SELECT * FROM episodes WHERE podcastId = :podcastId AND playedState != 'PLAYED'")
    suspend fun notPlayedForPodcast(podcastId: Long): List<EpisodeEntity>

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
            enclosureLength = :enclosureLength, imageUrl = :imageUrl,
            episodeNumber = :episodeNumber, seasonNumber = :seasonNumber,
            chaptersUrl = :chaptersUrl, link = :link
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
        episodeNumber: Int?,
        seasonNumber: Int?,
        chaptersUrl: String?,
        link: String?,
    )

    @Query("UPDATE episodes SET youtubeVideoId = :videoId, youtubeLinkSource = :source WHERE id = :id")
    suspend fun setYouTubeLink(id: Long, videoId: String?, source: YouTubeLinkSource?)

    /** Drops [podcastId]'s channel matches (the channel changed or was turned off); the user's own links stay. */
    @Query("UPDATE episodes SET youtubeVideoId = NULL, youtubeLinkSource = NULL WHERE podcastId = :podcastId AND youtubeLinkSource = 'CHANNEL'")
    suspend fun clearChannelMatches(podcastId: Long)

    /** [podcastId]'s episodes that a channel match could still link: no link of the user's and none matched yet. */
    @Query("SELECT * FROM episodes WHERE podcastId = :podcastId AND youtubeLinkSource IS NULL AND pubDate >= :since")
    suspend fun unlinkedForPodcast(podcastId: Long, since: Long): List<EpisodeEntity>

    /** Video ids already matched for [podcastId], so a video isn't matched to two episodes. */
    @Query("SELECT youtubeVideoId FROM episodes WHERE podcastId = :podcastId AND youtubeVideoId IS NOT NULL")
    suspend fun linkedVideoIds(podcastId: Long): List<String>

    /** [podcastId]'s feed `<link>`s, so channel matching skips videos the feed already links. */
    @Query("SELECT link FROM episodes WHERE podcastId = :podcastId AND link IS NOT NULL")
    suspend fun linksForPodcast(podcastId: Long): List<String>

    /** Episodes with a YouTube link of the user's or the channel's, for the backup file. */
    @Query("SELECT * FROM episodes WHERE youtubeLinkSource IS NOT NULL")
    suspend fun withYouTubeLink(): List<EpisodeEntity>

    @Query("UPDATE episodes SET positionMs = :positionMs, playedState = :state, lastPlayedAt = :now WHERE id = :id")
    suspend fun updateProgress(id: Long, positionMs: Long, state: PlayedState, now: Long)

    @Query("UPDATE episodes SET durationSec = :durationSec WHERE id = :id AND (durationSec IS NULL OR durationSec = 0)")
    suspend fun fillDuration(id: Long, durationSec: Long)

    @Query("UPDATE episodes SET playedState = 'PLAYED', positionMs = 0, playedAt = :now WHERE id IN (:ids)")
    suspend fun markPlayed(ids: List<Long>, now: Long)

    /** [now] becomes lastPlayedAt so sync can tell which side changed the episode last. */
    @Query("UPDATE episodes SET playedState = 'UNPLAYED', positionMs = 0, playedAt = NULL, lastPlayedAt = :now WHERE id IN (:ids)")
    suspend fun markUnplayed(ids: List<Long>, now: Long)

    @Query("SELECT * FROM episodes WHERE podcastId = :podcastId AND guid = :guid")
    suspend fun byGuid(podcastId: Long, guid: String): EpisodeEntity?

    @Query("SELECT * FROM episodes WHERE podcastId = :podcastId AND enclosureUrl = :url LIMIT 1")
    suspend fun byEnclosure(podcastId: Long, url: String): EpisodeEntity?

    /** Episodes whose state differs from a fresh, untouched episode (for backup and the first sync). */
    @Query("SELECT * FROM episodes WHERE playedState != 'UNPLAYED' OR positionMs > 0")
    suspend fun touched(): List<EpisodeEntity>

    @Query(
        """
        UPDATE episodes SET playedState = :state, positionMs = :positionMs, lastPlayedAt = :lastPlayedAt,
            playedAt = :playedAt
        WHERE id = :id
        """,
    )
    suspend fun restoreState(
        id: Long,
        state: PlayedState,
        positionMs: Long,
        lastPlayedAt: Long?,
        playedAt: Long?,
    )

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

    @Query("SELECT episodeId FROM downloads WHERE episodeId IN (:episodeIds)")
    suspend fun existing(episodeIds: List<Long>): List<Long>

    @Query("DELETE FROM downloads WHERE episodeId IN (:episodeIds)")
    suspend fun deleteAll(episodeIds: List<Long>)

    @Query("SELECT * FROM downloads WHERE status = 'DONE'")
    suspend fun completed(): List<DownloadEntity>

    @Query("SELECT COALESCE(SUM(bytesDownloaded), 0) FROM downloads WHERE status = 'DONE'")
    fun observeTotalBytes(): Flow<Long>

    @Query("SELECT d.episodeId FROM downloads d INNER JOIN episodes e ON e.id = d.episodeId WHERE d.status = 'DONE' AND e.playedState = 'PLAYED'")
    suspend fun playedCompleted(): List<Long>

    /** The next queued download of a runner's [lane], skipping the ones it already took. */
    @Query(
        "SELECT episodeId FROM downloads WHERE status = 'QUEUED' AND workId = :lane " +
            "AND episodeId NOT IN (:exclude) ORDER BY queuedAt, episodeId LIMIT 1",
    )
    suspend fun nextQueued(lane: String, exclude: List<Long>): Long?

    /** Downloads of a [lane] left running by a process that was stopped or killed. */
    @Query("UPDATE downloads SET status = 'QUEUED' WHERE status = 'RUNNING' AND workId = :lane")
    suspend fun requeueRunning(lane: String)

    /**
     * Waiting downloads from builds that gave each download its own WorkManager job: they go
     * to the [lane] runner instead. User-initiated jobs (`job:` ids) are left alone.
     */
    @Query(
        "UPDATE downloads SET workId = :lane, status = 'QUEUED' WHERE status IN ('QUEUED', 'RUNNING') " +
            "AND (workId IS NULL OR (workId NOT LIKE 'job:%' AND workId NOT IN (:lanes)))",
    )
    suspend fun adoptLegacy(lane: String, lanes: List<String>): Int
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

    @Query("SELECT folderId FROM podcast_folders WHERE podcastId = :podcastId")
    suspend fun folderIdFor(podcastId: Long): Long?

    @Query("SELECT podcastId FROM podcast_folders WHERE folderId = :folderId")
    suspend fun podcastIdsIn(folderId: Long): List<Long>

    /** Upsert, so adding a podcast that is already in another folder moves it. */
    @Upsert
    suspend fun setMemberships(rows: List<PodcastFolderEntity>)

    @Query("DELETE FROM podcast_folders WHERE podcastId IN (:podcastIds)")
    suspend fun removeMemberships(podcastIds: List<Long>)

    @Query("SELECT * FROM folders")
    suspend fun getAll(): List<FolderEntity>

    @Query("SELECT * FROM podcast_folders")
    suspend fun allMemberships(): List<PodcastFolderEntity>

    @Query("SELECT * FROM folders WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun byName(name: String): FolderEntity?
}

@Dao
interface LibraryOrderDao {
    @Query("SELECT * FROM library_order")
    fun observeAll(): Flow<List<LibraryOrderEntity>>

    @Query("SELECT * FROM library_order")
    suspend fun getAll(): List<LibraryOrderEntity>

    @Upsert
    suspend fun upsertAll(rows: List<LibraryOrderEntity>)

    @Query("DELETE FROM library_order WHERE itemKey IN (:keys)")
    suspend fun delete(keys: List<String>)
}

@Dao
interface SyncDao {
    @Upsert
    suspend fun upsertAction(action: PendingEpisodeAction)

    @Query("SELECT * FROM sync_episode_actions ORDER BY timestamp")
    suspend fun pendingActions(): List<PendingEpisodeAction>

    @Query("SELECT * FROM sync_episode_actions WHERE podcastUrl = :podcastUrl AND episodeUrl = :episodeUrl")
    suspend fun pendingAction(podcastUrl: String, episodeUrl: String): PendingEpisodeAction?

    /** Removes an uploaded action, unless a newer change replaced it while the upload ran. */
    @Query("DELETE FROM sync_episode_actions WHERE podcastUrl = :podcastUrl AND episodeUrl = :episodeUrl AND timestamp <= :uploadedTimestamp")
    suspend fun deleteAction(podcastUrl: String, episodeUrl: String, uploadedTimestamp: Long)

    @Upsert
    suspend fun upsertSubscriptionChange(change: PendingSubscriptionChange)

    @Query("SELECT * FROM sync_subscription_changes ORDER BY timestamp")
    suspend fun pendingSubscriptionChanges(): List<PendingSubscriptionChange>

    @Query("DELETE FROM sync_subscription_changes WHERE feedUrl = :feedUrl AND timestamp <= :uploadedTimestamp")
    suspend fun deleteSubscriptionChange(feedUrl: String, uploadedTimestamp: Long)

    @Query("DELETE FROM sync_episode_actions")
    suspend fun clearActions()

    @Query("DELETE FROM sync_subscription_changes")
    suspend fun clearSubscriptionChanges()
}

@Dao
interface AdSkipDao {
    @Query("SELECT * FROM episode_segments WHERE episodeId = :episodeId ORDER BY startMs")
    fun observeSegments(episodeId: Long): Flow<List<EpisodeSegmentEntity>>

    @Query("SELECT * FROM episode_segments WHERE episodeId = :episodeId ORDER BY startMs")
    suspend fun segments(episodeId: Long): List<EpisodeSegmentEntity>

    @Query("SELECT * FROM episode_segments WHERE episodeId = :episodeId AND source = :source ORDER BY startMs")
    suspend fun segmentsFrom(episodeId: Long, source: SegmentSource): List<EpisodeSegmentEntity>

    @Query("DELETE FROM episode_segments WHERE episodeId = :episodeId AND source = :source")
    suspend fun deleteSegments(episodeId: Long, source: SegmentSource)

    @Insert
    suspend fun insertSegments(segments: List<EpisodeSegmentEntity>)

    @Insert
    suspend fun insertSegment(segment: EpisodeSegmentEntity): Long

    @Query("UPDATE episode_segments SET startMs = :startMs, endMs = :endMs, catalogPending = :catalogPending WHERE id = :id")
    suspend fun updateMark(id: Long, startMs: Long, endMs: Long, catalogPending: Boolean)

    /** Marks a hand-marked ad as learned, unless its edges changed in the meantime. */
    @Query("UPDATE episode_segments SET catalogPending = 0 WHERE id = :id AND startMs = :startMs AND endMs = :endMs")
    suspend fun markLearned(id: Long, startMs: Long, endMs: Long)

    /** Episodes with hand-marked ads to add to the catalog, and the fingerprint to do it from. */
    @Query(
        """
        SELECT DISTINCT s.episodeId FROM episode_segments s INNER JOIN episode_fingerprints f ON f.episodeId = s.episodeId
        WHERE s.catalogPending = 1 AND s.rejected = 0 AND f.version = :version
        """,
    )
    suspend fun episodesWithPendingMarks(version: Int): List<Long>

    /**
     * Marks whose download is gone before it was fingerprinted stay in their episode but are never
     * learned: ads can sit at other times in a new download.
     */
    @Query(
        """
        UPDATE episode_segments SET catalogPending = 0 WHERE catalogPending = 1
            AND episodeId NOT IN (SELECT episodeId FROM downloads WHERE status = 'DONE')
            AND episodeId NOT IN (SELECT episodeId FROM episode_fingerprints)
        """,
    )
    suspend fun prunePendingMarks()

    @Query("UPDATE episode_segments SET rejected = 1 WHERE id = :id")
    suspend fun reject(id: Long)

    /** Every downloaded episode with whether it has been checked for repeated ads and how many ads it has. */
    @Query(
        """
        SELECT e.id AS episodeId, e.title AS episodeTitle, e.podcastId AS podcastId, p.title AS podcastTitle,
            CASE WHEN s.adSkipMode IS NULL OR s.adSkipMode = 'DEFAULT' THEN :global ELSE s.adSkipMode END AS adSkipMode,
            EXISTS(SELECT 1 FROM episode_fingerprints f WHERE f.episodeId = e.id AND f.version = :version) AS checked,
            (SELECT COUNT(*) FROM episode_segments g WHERE g.episodeId = e.id AND g.rejected = 0) AS ads
        FROM episodes e
        INNER JOIN downloads d ON d.episodeId = e.id
        INNER JOIN podcasts p ON p.id = e.podcastId
        LEFT JOIN podcast_settings s ON s.podcastId = e.podcastId
        WHERE d.status = 'DONE'
        ORDER BY p.title COLLATE NOCASE, e.pubDate DESC
        """,
    )
    fun observeDownloadedAdStatus(version: Int, global: String): Flow<List<DownloadedAdStatus>>

    /** Podcasts whose effective mode (their own, or [global] for Default) isn't OFF. */
    @Query(
        """
        SELECT p.id FROM podcasts p LEFT JOIN podcast_settings s ON s.podcastId = p.id
        WHERE (CASE WHEN s.adSkipMode IS NULL OR s.adSkipMode = 'DEFAULT' THEN :global ELSE s.adSkipMode END) != 'OFF'
        """,
    )
    suspend fun adSkippingPodcasts(global: String): List<Long>

    @Query("SELECT * FROM episode_segments WHERE id = :id")
    suspend fun segment(id: Long): EpisodeSegmentEntity?

    // ---- Ad catalog ----

    @Query("SELECT * FROM ad_catalog WHERE version = :version")
    suspend fun catalog(version: Int): List<AdCatalogEntity>

    /** The catalog without its fingerprints, for the Known ads screen, most recently heard first. */
    @Query(
        """
        SELECT c.id, c.rejected, c.lengthMs, p.title AS podcastTitle, c.firstSeenAt, c.lastSeenAt, c.matchCount
        FROM ad_catalog c LEFT JOIN podcasts p ON p.id = c.sourcePodcastId
        WHERE c.version = :version ORDER BY c.lastSeenAt DESC
        """,
    )
    fun observeCatalogEntries(version: Int): Flow<List<CatalogEntryRow>>

    @Query("DELETE FROM ad_catalog WHERE id IN (:ids)")
    suspend fun deleteCatalogEntries(ids: List<Long>)

    /** Every episode with a stored fingerprint, downloaded or not. */
    @Query("SELECT episodeId FROM episode_fingerprints WHERE version = :version")
    suspend fun fingerprintedEpisodes(version: Int): List<Long>

    @Query(
        """
        SELECT e.id AS episodeId, e.title AS episodeTitle, p.title AS podcastTitle
        FROM episodes e INNER JOIN podcasts p ON p.id = e.podcastId WHERE e.id IN (:ids)
        """,
    )
    suspend fun episodeTitles(ids: List<Long>): List<EpisodeTitleRow>

    @Query("DELETE FROM episode_segments WHERE id = :id")
    suspend fun deleteSegment(id: Long)

    @Insert
    suspend fun insertCatalog(entry: AdCatalogEntity): Long

    @Query("UPDATE ad_catalog SET lastSeenAt = :at, matchCount = matchCount + 1 WHERE id IN (:ids)")
    suspend fun touchCatalog(ids: List<Long>, at: Long)

    @Query("UPDATE ad_catalog SET rejected = :rejected WHERE id IN (:ids)")
    suspend fun setCatalogRejected(ids: List<Long>, rejected: Boolean)

    /** Drops entries of other fingerprint versions and ads not heard since [before]. */
    @Query("DELETE FROM ad_catalog WHERE version != :version OR lastSeenAt < :before")
    suspend fun pruneCatalog(version: Int, before: Long)

    /** Keeps the [keep] most recently heard entries. */
    @Query("DELETE FROM ad_catalog WHERE id NOT IN (SELECT id FROM ad_catalog ORDER BY lastSeenAt DESC LIMIT :keep)")
    suspend fun capCatalog(keep: Int)

    @Query("SELECT COUNT(*) FROM ad_catalog WHERE version = :version AND rejected = :rejected")
    fun observeCatalogCount(version: Int, rejected: Boolean): Flow<Int>

    @Query("UPDATE ad_catalog SET rejected = :rejected, lastSeenAt = :lastSeenAt, matchCount = :matchCount WHERE id = :id")
    suspend fun updateCatalogEntry(id: Long, rejected: Boolean, lastSeenAt: Long, matchCount: Int)

    /** Downloaded, not yet played episodes with a fingerprint: the ones worth searching for new catalog ads. */
    @Query(
        """
        SELECT f.episodeId FROM episode_fingerprints f
        INNER JOIN downloads d ON d.episodeId = f.episodeId
        INNER JOIN episodes e ON e.id = f.episodeId
        WHERE d.status = 'DONE' AND e.playedState != 'PLAYED' AND f.version = :version AND f.episodeId != :exclude
        """,
    )
    suspend fun searchableEpisodes(version: Int, exclude: Long): List<Long>

    @Query("DELETE FROM ad_catalog")
    suspend fun clearCatalog()

    @Query("UPDATE episode_segments SET rejected = 0 WHERE id = :id")
    suspend fun restore(id: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM episode_fingerprints WHERE episodeId = :episodeId AND version = :version)")
    fun observeHasFingerprint(episodeId: Long, version: Int): Flow<Boolean>

    @Upsert
    suspend fun upsertFingerprint(fingerprint: EpisodeFingerprintEntity)

    @Query("SELECT * FROM episode_fingerprints WHERE episodeId = :episodeId")
    suspend fun fingerprint(episodeId: Long): EpisodeFingerprintEntity?

    /** Newest fingerprinted episodes of a podcast, by episode date. */
    @Query(
        """
        SELECT f.episodeId FROM episode_fingerprints f INNER JOIN episodes e ON e.id = f.episodeId
        WHERE f.podcastId = :podcastId AND f.version = :version AND f.episodeId != :exclude
        ORDER BY e.pubDate DESC LIMIT :limit
        """,
    )
    suspend fun recentFingerprinted(podcastId: Long, version: Int, exclude: Long, limit: Int): List<Long>

    /**
     * Drops a podcast's stale fingerprints, and those of episodes no longer downloaded beyond the
     * [keep] newest (by episode date). Downloaded episodes always keep theirs.
     */
    @Query(
        """
        DELETE FROM episode_fingerprints WHERE podcastId = :podcastId AND (version != :version OR (
            episodeId NOT IN (SELECT episodeId FROM downloads WHERE status = 'DONE')
            AND episodeId NOT IN (
                SELECT f.episodeId FROM episode_fingerprints f INNER JOIN episodes e ON e.id = f.episodeId
                WHERE f.podcastId = :podcastId AND f.version = :version ORDER BY e.pubDate DESC LIMIT :keep
            )
        ))
        """,
    )
    suspend fun pruneFingerprints(podcastId: Long, version: Int, keep: Int)

    /** Downloaded episodes of a podcast that have no fingerprint of [version] yet, newest first. */
    @Query(
        """
        SELECT e.id FROM episodes e INNER JOIN downloads d ON d.episodeId = e.id
        WHERE e.podcastId = :podcastId AND d.status = 'DONE'
            AND e.id NOT IN (SELECT episodeId FROM episode_fingerprints WHERE version = :version)
        ORDER BY e.pubDate DESC LIMIT :limit
        """,
    )
    suspend fun downloadedWithoutFingerprint(podcastId: Long, version: Int, limit: Int): List<Long>

    // ---- Ad check queue ----

    @Query("SELECT * FROM ad_checks WHERE episodeId = :episodeId")
    suspend fun check(episodeId: Long): AdCheckEntity?

    /** Adds checks; episodes already in the queue (waiting, running or failed) are left as they are. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertChecks(checks: List<AdCheckEntity>): List<Long>

    @Upsert
    suspend fun upsertCheck(check: AdCheckEntity)

    /** The next check to run: the user's own first, then in the order asked for. */
    @Query("SELECT * FROM ad_checks WHERE state = 'WAITING' ORDER BY manual DESC, requestedAt, episodeId LIMIT 1")
    suspend fun nextCheck(): AdCheckEntity?

    @Query("UPDATE ad_checks SET manual = 1 WHERE episodeId = :episodeId")
    suspend fun setCheckManual(episodeId: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM ad_checks WHERE state = 'WAITING' AND manual = 1)")
    suspend fun hasWaitingManualCheck(): Boolean

    @Query("UPDATE ad_checks SET state = :state, error = :error WHERE episodeId = :episodeId")
    suspend fun setCheckState(episodeId: Long, state: AdCheckState, error: String? = null)

    @Query("UPDATE ad_checks SET progress = :progress WHERE episodeId = :episodeId")
    suspend fun setCheckProgress(episodeId: Long, progress: Float)

    @Query("UPDATE ad_checks SET partialHashes = :hashes, partialFileSize = :fileSize WHERE episodeId = :episodeId")
    suspend fun saveCheckPartial(episodeId: Long, hashes: ByteArray?, fileSize: Long?)

    @Query("DELETE FROM ad_checks WHERE episodeId = :episodeId")
    suspend fun deleteCheck(episodeId: Long)

    /** Checks left running by a process that was stopped or killed. */
    @Query("UPDATE ad_checks SET state = 'WAITING' WHERE state = 'RUNNING'")
    suspend fun requeueRunningChecks()

    /** Checks of episodes that are no longer downloaded can't run. */
    @Query("DELETE FROM ad_checks WHERE episodeId NOT IN (SELECT episodeId FROM downloads WHERE status = 'DONE')")
    suspend fun pruneChecks()

    @Query("SELECT episodeId, state, manual, progress, error FROM ad_checks WHERE episodeId = :episodeId")
    fun observeCheck(episodeId: Long): Flow<AdCheckStatus?>

    /** Every check with its episode, podcast and ad count, in one query (the screen used to look each up). */
    @Query(
        """
        SELECT c.episodeId, c.state, c.manual, c.progress, c.error, e.title AS episodeTitle, p.title AS podcastTitle,
            (SELECT COUNT(*) FROM episode_segments g WHERE g.episodeId = c.episodeId AND g.rejected = 0) AS ads
        FROM ad_checks c
        INNER JOIN episodes e ON e.id = c.episodeId
        INNER JOIN podcasts p ON p.id = e.podcastId
        ORDER BY CASE c.state WHEN 'RUNNING' THEN 0 WHEN 'WAITING' THEN 1 ELSE 2 END, c.manual DESC, c.requestedAt
        """,
    )
    fun observeCheckJobs(): Flow<List<AdCheckJob>>
}

/** A downloaded episode's ad-check state, for the Ad detection screen. */
/** A catalog entry, as the Known ads screen lists it. */
data class CatalogEntryRow(
    val id: Long,
    val rejected: Boolean,
    val lengthMs: Long,
    /** The podcast it was first found in, while that podcast is still subscribed. */
    val podcastTitle: String?,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val matchCount: Int,
)

data class EpisodeTitleRow(val episodeId: Long, val episodeTitle: String, val podcastTitle: String)

data class DownloadedAdStatus(
    val episodeId: Long,
    val episodeTitle: String,
    val podcastId: Long,
    val podcastTitle: String,
    /** The effective mode (Default already resolved). */
    val adSkipMode: AdSkipMode,
    val checked: Boolean,
    val ads: Int,
)
