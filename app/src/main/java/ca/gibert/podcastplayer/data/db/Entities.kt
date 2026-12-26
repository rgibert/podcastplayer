package ca.gibert.podcastplayer.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(
    tableName = "podcasts",
    indices = [Index(value = ["feedUrl"], unique = true)],
)
data class PodcastEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val feedUrl: String,
    val title: String,
    val author: String?,
    val description: String?,
    val artworkUrl: String?,
    val website: String?,
    val subscribedAt: Long,
    val lastRefreshedAt: Long? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val latestEpisodeAt: Long? = null,
)

enum class AutoAddMode { OFF, TOP, BOTTOM }

enum class EpisodeSort { NEWEST_FIRST, OLDEST_FIRST }

/** Commercial skipping: a global setting, overridable per podcast. Added in DB v8. */
enum class AdSkipMode {
    /** Per podcast only: follow the global setting. */
    DEFAULT,
    OFF,

    /** Shows a "Skip ad" button while an ad plays. */
    BUTTON,

    /** Jumps over ads by itself, with an Undo. */
    AUTO,
}

@Entity(
    tableName = "podcast_settings",
    foreignKeys = [
        ForeignKey(
            entity = PodcastEntity::class,
            parentColumns = ["id"],
            childColumns = ["podcastId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PodcastSettingsEntity(
    @PrimaryKey val podcastId: Long,
    /** When false the global playback effects apply. */
    val effectsOverride: Boolean = false,
    val speed: Float = 1.0f,
    val trimSilence: Boolean = false,
    val volumeBoost: Boolean = false,
    val skipIntroSec: Int = 0,
    val skipOutroSec: Int = 0,
    val autoDownload: Boolean = false,
    val autoAddToQueue: AutoAddMode = AutoAddMode.OFF,
    val notifyNewEpisodes: Boolean = true,
    val episodeSort: EpisodeSort = EpisodeSort.NEWEST_FIRST,
    /**
     * Whether played episodes are listed on the podcast page. Added in DB v2 (as "show archived";
     * archived and played were merged in v12).
     */
    @ColumnInfo(name = "showArchived", defaultValue = "0") val showPlayed: Boolean = false,
    /**
     * New episodes whose title matches this regex (case-insensitive, anywhere in the title)
     * are marked played as they arrive. Null or blank means off. Added in DB v7 (as auto-archive).
     */
    @ColumnInfo(name = "autoArchiveRegex") val autoMarkPlayedRegex: String? = null,
    /** Commercial skipping for this podcast. Added in DB v8. */
    val adSkipMode: AdSkipMode = AdSkipMode.DEFAULT,
    /**
     * Shortest repeated audio counted as an ad, in seconds; null for the default
     * ([ca.gibert.podcastplayer.adskip.AdSkipRepository.MIN_REPEAT_MS]). Added in DB v13.
     */
    val minAdSec: Int? = null,
    /**
     * The show's YouTube channel (`UC…` id); its uploads are matched to episodes by title and
     * date. Null means off. Added in DB v11.
     */
    val youtubeChannelId: String? = null,
    /** The channel's name, for display. Added in DB v11. */
    val youtubeChannelTitle: String? = null,
)

/** The mode that applies: a podcast's own, or [global] when it follows the default. */
fun AdSkipMode.resolve(global: AdSkipMode): AdSkipMode =
    when {
        this != AdSkipMode.DEFAULT -> this
        global == AdSkipMode.DEFAULT -> AdSkipMode.OFF
        else -> global
    }

enum class PlayedState { UNPLAYED, IN_PROGRESS, PLAYED }

/** Where an episode's YouTube video came from, when it isn't the feed's `<link>`. Added in DB v11. */
enum class YouTubeLinkSource {
    /** Pasted by the user; wins over everything else. */
    MANUAL,

    /** Matched from the podcast's YouTube channel; the feed's link still wins over it. */
    CHANNEL,

    /** The user removed the link: no video, even if the feed or channel has one. */
    REMOVED,
}

@Entity(
    tableName = "episodes",
    foreignKeys = [
        ForeignKey(
            entity = PodcastEntity::class,
            parentColumns = ["id"],
            childColumns = ["podcastId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["podcastId", "guid"], unique = true),
        Index(value = ["pubDate"]),
    ],
)
data class EpisodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val podcastId: Long,
    val guid: String,
    val title: String,
    val description: String?,
    val pubDate: Long,
    val durationSec: Long?,
    val enclosureUrl: String,
    val enclosureType: String?,
    val enclosureLength: Long?,
    val imageUrl: String?,
    val playedState: PlayedState = PlayedState.UNPLAYED,
    val positionMs: Long = 0,
    val lastPlayedAt: Long? = null,
    val playedAt: Long? = null,
    /** From `itunes:episode` / `podcast:episode`. Added in DB v6. */
    val episodeNumber: Int? = null,
    /** From `itunes:season` / `podcast:season`. Added in DB v6. */
    val seasonNumber: Int? = null,
    /** Podcasting 2.0 `<podcast:chapters>` JSON file. Added in DB v8. */
    val chaptersUrl: String? = null,
    /** The item's `<link>` from the feed (often a web page, sometimes a YouTube video). Added in DB v11. */
    val link: String? = null,
    /** A video linked by the user or matched from the podcast's channel; see [youTubeVideo]. Added in DB v11. */
    val youtubeVideoId: String? = null,
    /** Where [youtubeVideoId] came from, or [YouTubeLinkSource.REMOVED]; null when never set. Added in DB v11. */
    val youtubeLinkSource: YouTubeLinkSource? = null,
) {
    /**
     * The episode's YouTube video id, if it has one: the user's own link first, then the feed's
     * `<link>` when it points at a video, then a match from the podcast's channel.
     */
    fun youTubeVideo(): String? = when (youtubeLinkSource) {
        YouTubeLinkSource.MANUAL -> youtubeVideoId
        YouTubeLinkSource.REMOVED -> null
        YouTubeLinkSource.CHANNEL -> feedYouTubeVideo() ?: youtubeVideoId
        null -> feedYouTubeVideo()
    }

    /** The video the feed's `<link>` points at, if it's a YouTube video. */
    fun feedYouTubeVideo(): String? = ca.gibert.podcastplayer.youtube.YouTubeIds.videoId(link)
}

enum class DownloadStatus { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

@Entity(
    tableName = "downloads",
    foreignKeys = [
        ForeignKey(
            entity = EpisodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["episodeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class DownloadEntity(
    @PrimaryKey val episodeId: Long,
    val status: DownloadStatus,
    val localPath: String?,
    val bytesDownloaded: Long = 0,
    val totalBytes: Long? = null,
    val etag: String? = null,
    val attempts: Int = 0,
    val errorMessage: String? = null,
    /**
     * What runs the download: `job:<id>` for a user-initiated job, or the WorkManager lane
     * ([ca.gibert.podcastplayer.download.Downloads.LANE_AUTO] or `LANE_MANUAL`) whose runner picks it up.
     */
    val workId: String? = null,
    val completedAt: Long? = null,
    /** When it was queued; runners take queued downloads in this order. */
    @ColumnInfo(defaultValue = "0") val queuedAt: Long = 0,
)

@Entity(
    tableName = "queue",
    foreignKeys = [
        ForeignKey(
            entity = EpisodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["episodeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["position"])],
)
data class QueueItemEntity(
    @PrimaryKey val episodeId: Long,
    val position: Double,
)

/** Episode joined with its podcast and download, for list rows and the player. */
data class EpisodeWithPodcast(
    @Embedded val episode: EpisodeEntity,
    @Relation(parentColumn = "podcastId", entityColumn = "id")
    val podcast: PodcastEntity,
    @Relation(parentColumn = "id", entityColumn = "episodeId")
    val download: DownloadEntity?,
) {
    val artworkUrl: String? get() = episode.imageUrl ?: podcast.artworkUrl
    val isDownloaded: Boolean get() = download.let { it != null && it.status == DownloadStatus.DONE && it.localPath != null }
}

/** Podcast with its unplayed count and folder, for the library grid. */
data class PodcastWithCounts(
    @Embedded val podcast: PodcastEntity,
    val unplayedCount: Int,
    val folderId: Long? = null,
)

/** A user-made group of podcasts in the library (Pocket Casts' "folders"). */
@Entity(tableName = "folders")
data class FolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** Index into the UI's folder colour palette. */
    val color: Int = 0,
    val createdAt: Long,
)

/**
 * Folder membership. A podcast is in at most one folder, so podcastId is the key.
 * Deleting a folder or unsubscribing removes the row; the podcast itself is untouched.
 */
@Entity(
    tableName = "podcast_folders",
    foreignKeys = [
        ForeignKey(
            entity = PodcastEntity::class,
            parentColumns = ["id"],
            childColumns = ["podcastId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["folderId"])],
)
data class PodcastFolderEntity(
    @PrimaryKey val podcastId: Long,
    val folderId: Long,
)

/**
 * Position of one tile in the library's custom ("drag to reorder") order. [itemKey] is the
 * tile's key: `p<podcastId>` or `f<folderId>`. Positions are compared within one level
 * (the top of the library, or the inside of one folder). Tiles without a row are new and
 * show first. Ids are never reused, so rows left by unsubscribed shows are harmless.
 */
@Entity(tableName = "library_order")
data class LibraryOrderEntity(
    @PrimaryKey val itemKey: String,
    val position: Int,
)

/** gPodder episode actions this app sends. Other actions (download, delete) are ignored on receipt. */
enum class SyncAction { PLAY, NEW }

/**
 * A local episode change waiting to be uploaded to the sync service. Keyed by feed and
 * enclosure URL (the gPodder identity of an episode), so only the latest change per episode
 * is kept, and the row outlives the episode if it is unsubscribed before the upload.
 */
@Entity(tableName = "sync_episode_actions", primaryKeys = ["podcastUrl", "episodeUrl"])
data class PendingEpisodeAction(
    val podcastUrl: String,
    val episodeUrl: String,
    val guid: String?,
    val action: SyncAction,
    /** Epoch millis of the local change. */
    val timestamp: Long,
    val startedSec: Long? = null,
    val positionSec: Long? = null,
    val totalSec: Long? = null,
)

/** A local subscribe/unsubscribe waiting to be uploaded; latest change per feed wins. */
@Entity(tableName = "sync_subscription_changes")
data class PendingSubscriptionChange(
    @PrimaryKey val feedUrl: String,
    val subscribed: Boolean,
    val timestamp: Long,
)

/** Where an ad segment was found. */
enum class SegmentSource {
    /** An ad chapter in the feed's chapters file. */
    CHAPTER_FEED,

    /** An ad chapter in the audio file's ID3 tags. */
    CHAPTER_ID3,

    /** Audio this episode shares with another episode of the same podcast. */
    REPEAT,

    /** Marked by the user with "This is an ad". Added after v13. */
    MANUAL,
}

/** A stretch of an episode to skip (or, when [rejected], one the user said isn't an ad). */
@Entity(
    tableName = "episode_segments",
    foreignKeys = [
        ForeignKey(
            entity = EpisodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["episodeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["episodeId"])],
)
data class EpisodeSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val episodeId: Long,
    val startMs: Long,
    /** Exclusive. */
    val endMs: Long,
    val source: SegmentSource,
    val label: String? = null,
    val rejected: Boolean = false,
    /** A [SegmentSource.MANUAL] ad whose audio is still to be added to the ad catalog. Added in DB v14. */
    @ColumnInfo(defaultValue = "0") val catalogPending: Boolean = false,
)

/**
 * Audio fingerprint of a downloaded episode, kept after the file is deleted so later episodes
 * can be compared with it. Only the newest few per podcast are kept.
 */
@Entity(
    tableName = "episode_fingerprints",
    foreignKeys = [
        ForeignKey(
            entity = EpisodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["episodeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["podcastId"])],
)
class EpisodeFingerprintEntity(
    @PrimaryKey val episodeId: Long,
    val podcastId: Long,
    /** [ca.gibert.podcastplayer.adskip.Fingerprinter.VERSION] that made [hashes]. */
    val version: Int,
    /** Little-endian 32-bit hashes, one per hop. */
    val hashes: ByteArray,
    val createdAt: Long,
)

/**
 * A known ad: the fingerprint of just its audio, kept after its episode is gone and matched
 * against new episodes of every podcast. [rejected] entries are audio the user said isn't an ad
 * (e.g. an intro); matches of them are stored rejected. Added in DB v9.
 */
@Entity(tableName = "ad_catalog", indices = [Index(value = ["lastSeenAt"])])
class AdCatalogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** [ca.gibert.podcastplayer.adskip.Fingerprinter.VERSION] that made [hashes]. */
    val version: Int,
    val hashes: ByteArray,
    val lengthMs: Long,
    val rejected: Boolean = false,
    /** Podcast it was first found in; not a foreign key, the entry outlives the podcast. */
    val sourcePodcastId: Long?,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val matchCount: Int = 0,
)

enum class AdCheckState { WAITING, RUNNING, FAILED }

/**
 * An episode waiting for, going through, or failed in an ad check. The row is deleted once the
 * check is done (the episode then has a fingerprint). One [ca.gibert.podcastplayer.adskip.AdAnalysisWorker]
 * works through the waiting rows, [manual] ones first.
 */
@Entity(
    tableName = "ad_checks",
    foreignKeys = [
        ForeignKey(
            entity = EpisodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["episodeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
class AdCheckEntity(
    @PrimaryKey val episodeId: Long,
    val state: AdCheckState,
    /** Asked for by the user: runs before automatic checks, even if the podcast's skipping is off. */
    val manual: Boolean,
    val requestedAt: Long,
    /** 0..1 while running; kept while waiting after being interrupted. */
    val progress: Float = 0f,
    val error: String? = null,
    /** Hashes fingerprinted so far, so an interrupted check resumes instead of starting over. */
    val partialHashes: ByteArray? = null,
    /** Size of the audio file [partialHashes] came from; a different file starts over. */
    val partialFileSize: Long? = null,
)

/** An ad check as the UI shows it (without the partial fingerprint). */
data class AdCheckStatus(
    val episodeId: Long,
    val state: AdCheckState,
    val manual: Boolean,
    val progress: Float,
    val error: String?,
)

/** An ad check with what the Ad detection screen lists with it, from one query. */
data class AdCheckJob(
    val episodeId: Long,
    val state: AdCheckState,
    val manual: Boolean,
    val progress: Float,
    val error: String?,
    val episodeTitle: String,
    val podcastTitle: String,
    val ads: Int,
)
