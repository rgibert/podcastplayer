package ca.gibert.podcastplayer.backup

import ca.gibert.podcastplayer.data.db.AdCatalogEntity
import ca.gibert.podcastplayer.adskip.AdSkipRepository
import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.AutoAddMode
import ca.gibert.podcastplayer.data.db.EpisodeEntity
import ca.gibert.podcastplayer.data.db.EpisodeSort
import ca.gibert.podcastplayer.data.db.LibraryOrderEntity
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.db.PodcastSettingsEntity
import ca.gibert.podcastplayer.data.db.YouTubeLinkSource
import ca.gibert.podcastplayer.data.repo.Library
import ca.gibert.podcastplayer.data.settings.LibrarySort
import ca.gibert.podcastplayer.data.settings.PlaybackEffects
import ca.gibert.podcastplayer.youtube.YouTubeIds
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

/**
 * The backup file. Everything is keyed by feed URL and episode GUID (with the enclosure URL
 * as a fallback), never by database ids, so it restores onto any install.
 */
@Serializable
data class BackupFile(
    val formatVersion: Int = FORMAT_VERSION,
    val app: String = "Podcast Player",
    /** ISO-8601 UTC. */
    val createdAt: String = "",
    val subscriptions: List<BackupPodcast> = emptyList(),
    val folders: List<BackupFolder> = emptyList(),
    val episodes: List<BackupEpisode> = emptyList(),
    // No Up Next: the queue is listening-in-progress state, not something to restore.
    // Older files still carry an `upNext` list; it is ignored like any unknown key.
    /** Podcasts grid sort and custom order. Absent from files made before drag to reorder. */
    val library: BackupLibrary? = null,
    /** The global playback effects (speed, trim silence, volume boost). Absent from older files. */
    val playback: BackupPlaybackEffects? = null,
    /** Global Skip ads setting. Absent from files made before commercial skip. */
    val adSkipMode: AdSkipMode? = null,
    /** Known ads and "Not an ad" audio from the ad catalog. */
    val adCatalog: List<BackupAd> = emptyList(),
) {
    companion object {
        const val FORMAT_VERSION = 1
    }
}

@Serializable
data class BackupPodcast(
    val feedUrl: String,
    val title: String = "",
    val subscribedAt: Long = 0,
    val settings: BackupPodcastSettings? = null,
)

@Serializable
data class BackupPodcastSettings(
    val effectsOverride: Boolean = false,
    /** The override effects: only written when [effectsOverride] is on, otherwise null (omitted). */
    val speed: Float? = null,
    val trimSilence: Boolean? = null,
    val volumeBoost: Boolean? = null,
    val skipIntroSec: Int = 0,
    val skipOutroSec: Int = 0,
    val autoDownload: Boolean = false,
    val autoAddToQueue: AutoAddMode = AutoAddMode.OFF,
    val notifyNewEpisodes: Boolean = true,
    val episodeSort: EpisodeSort = EpisodeSort.NEWEST_FIRST,
    /** Named for archived episodes, which were merged into played. */
    @SerialName("showArchived") val showPlayed: Boolean = false,
    /** Auto-mark-played title regex; null (omitted) when off. Named for the auto-archive it replaced. */
    @SerialName("autoArchiveRegex") val autoMarkPlayedRegex: String? = null,
    val adSkipMode: AdSkipMode = AdSkipMode.DEFAULT,
    /** Shortest ad in seconds; null (omitted) for the default. */
    val minAdSec: Int? = null,
    /** YouTube channel id; null (omitted) when off. */
    val youtubeChannelId: String? = null,
    val youtubeChannelTitle: String? = null,
) {
    fun toEntity(podcastId: Long): PodcastSettingsEntity {
        val defaults = PodcastSettingsEntity(podcastId = podcastId)
        return PodcastSettingsEntity(
            podcastId = podcastId,
            effectsOverride = effectsOverride,
            speed = speed?.takeIf { effectsOverride } ?: defaults.speed,
            trimSilence = trimSilence?.takeIf { effectsOverride } ?: defaults.trimSilence,
            volumeBoost = volumeBoost?.takeIf { effectsOverride } ?: defaults.volumeBoost,
            skipIntroSec = skipIntroSec,
            skipOutroSec = skipOutroSec,
            autoDownload = autoDownload,
            autoAddToQueue = autoAddToQueue,
            notifyNewEpisodes = notifyNewEpisodes,
            episodeSort = episodeSort,
            showPlayed = showPlayed,
            autoMarkPlayedRegex = autoMarkPlayedRegex?.takeIf { it.isNotBlank() },
            adSkipMode = adSkipMode,
            minAdSec = minAdSec?.takeIf { it in AdSkipRepository.MIN_AD_SEC_RANGE },
            youtubeChannelId = youtubeChannelId?.takeIf(YouTubeIds::isChannelId),
            youtubeChannelTitle = youtubeChannelTitle.takeIf { youtubeChannelId != null },
        )
    }

    companion object {
        fun from(s: PodcastSettingsEntity) = BackupPodcastSettings(
            effectsOverride = s.effectsOverride,
            speed = s.speed.takeIf { s.effectsOverride },
            trimSilence = s.trimSilence.takeIf { s.effectsOverride },
            volumeBoost = s.volumeBoost.takeIf { s.effectsOverride },
            skipIntroSec = s.skipIntroSec,
            skipOutroSec = s.skipOutroSec,
            autoDownload = s.autoDownload,
            autoAddToQueue = s.autoAddToQueue,
            notifyNewEpisodes = s.notifyNewEpisodes,
            episodeSort = s.episodeSort,
            showPlayed = s.showPlayed,
            autoMarkPlayedRegex = s.autoMarkPlayedRegex?.takeIf { it.isNotBlank() },
            adSkipMode = s.adSkipMode,
            minAdSec = s.minAdSec,
            youtubeChannelId = s.youtubeChannelId,
            youtubeChannelTitle = s.youtubeChannelTitle,
        )
    }
}

/** An ad catalog entry: the fingerprint of an ad's audio, not times in an episode. */
@Serializable
data class BackupAd(
    /** Fingerprint version; entries of another version are skipped on restore. */
    val version: Int,
    /** Little-endian 32-bit hashes, Base64. */
    val hashes: String,
    val lengthMs: Long = 0,
    val rejected: Boolean = false,
    val firstSeenAt: Long = 0,
    val lastSeenAt: Long = 0,
    val matchCount: Int = 0,
) {
    /** Throws [IllegalArgumentException] for hashes that aren't valid Base64. */
    fun toEntity() = AdCatalogEntity(
        version = version,
        hashes = Base64.getDecoder().decode(hashes),
        lengthMs = lengthMs,
        rejected = rejected,
        sourcePodcastId = null,
        firstSeenAt = firstSeenAt,
        lastSeenAt = lastSeenAt,
        matchCount = matchCount,
    )

    companion object {
        fun from(e: AdCatalogEntity) = BackupAd(
            version = e.version,
            hashes = Base64.getEncoder().encodeToString(e.hashes),
            lengthMs = e.lengthMs,
            rejected = e.rejected,
            firstSeenAt = e.firstSeenAt,
            lastSeenAt = e.lastSeenAt,
            matchCount = e.matchCount,
        )
    }
}

@Serializable
data class BackupPlaybackEffects(
    val speed: Float = 1.0f,
    val trimSilence: Boolean = false,
    val volumeBoost: Boolean = false,
) {
    fun toEffects() = PlaybackEffects(speed = speed, trimSilence = trimSilence, volumeBoost = volumeBoost)

    companion object {
        fun from(e: PlaybackEffects) = BackupPlaybackEffects(e.speed, e.trimSilence, e.volumeBoost)
    }
}

@Serializable
data class BackupFolder(
    val name: String,
    val color: Int = 0,
    val feedUrls: List<String> = emptyList(),
)

/**
 * The Podcasts grid's sort, and its custom (drag to reorder) order. Positions are within a
 * level: a show's is among the shows of its folder (see [BackupFolder.feedUrls]) or, when it
 * isn't in one, among the top-level tiles, like each folder's.
 */
@Serializable
data class BackupLibrary(
    val sort: LibrarySort? = null,
    /** Position by feed URL. */
    val podcastOrder: Map<String, Int> = emptyMap(),
    /** Position by folder name (folders are matched by name on restore). */
    val folderOrder: Map<String, Int> = emptyMap(),
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BackupEpisode(
    val feedUrl: String,
    val guid: String,
    val enclosureUrl: String = "",
    val playedState: PlayedState = PlayedState.UNPLAYED,
    val positionMs: Long = 0,
    val lastPlayedAt: Long? = null,
    val playedAt: Long? = null,
    /**
     * Only read, from backups made before archived was merged into played: an archived episode
     * is restored as played. Never written.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val archived: Boolean = false,
    /** A YouTube link the user chose (or removed), or one matched from the channel. Absent when none. */
    val youtubeLinkSource: YouTubeLinkSource? = null,
    val youtubeVideoId: String? = null,
) {
    /** When this state was last changed, or 0 if never. */
    val changedAt: Long get() = maxOf(lastPlayedAt ?: 0, playedAt ?: 0)

    companion object {
        fun from(e: EpisodeEntity, feedUrl: String) = BackupEpisode(
            feedUrl = feedUrl,
            guid = e.guid,
            enclosureUrl = e.enclosureUrl,
            playedState = e.playedState,
            positionMs = e.positionMs,
            lastPlayedAt = e.lastPlayedAt,
            playedAt = e.playedAt,
            youtubeLinkSource = e.youtubeLinkSource,
            youtubeVideoId = e.youtubeVideoId,
        )
    }
}

object BackupCodec {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    fun encode(file: BackupFile): String = json.encodeToString(BackupFile.serializer(), file)

    /** Rejects files that aren't a Podcast Player backup, or come from a newer format. */
    fun decode(text: String): BackupFile {
        val file = json.decodeFromString(BackupFile.serializer(), text)
        require(file.formatVersion in 1..BackupFile.FORMAT_VERSION) {
            "This backup was made by a newer version of Podcast Player"
        }
        return file
    }

    /**
     * The custom-order rows to restore from [library], given the ids of the podcasts (by feed
     * URL) and folders (by lower-cased name) that now exist. Unknown ones are skipped.
     */
    fun restoredOrder(
        library: BackupLibrary,
        podcastIds: Map<String, Long>,
        folderIdsByName: Map<String, Long>,
    ): List<LibraryOrderEntity> = buildList {
        library.podcastOrder.forEach { (feedUrl, pos) ->
            podcastIds[feedUrl]?.let { add(LibraryOrderEntity(Library.podcastKey(it), pos)) }
        }
        library.folderOrder.forEach { (name, pos) ->
            folderIdsByName[name.lowercase()]?.let { add(LibraryOrderEntity(Library.folderKey(it), pos)) }
        }
    }

    /**
     * The settings to store for a podcast that is already subscribed, or null to keep its own:
     * the backup's apply only while the local ones are still the defaults, so a restore never
     * undoes a change made on this install.
     */
    fun restoredSettings(local: PodcastSettingsEntity?, backup: BackupPodcastSettings?, podcastId: Long): PodcastSettingsEntity? {
        if (backup == null) return null
        if (local != null && local != PodcastSettingsEntity(podcastId = podcastId)) return null
        return backup.toEntity(podcastId).takeIf { it != local }
    }

    /** The global playback effects to apply, or null to keep the local ones (changed from the defaults). */
    fun restoredEffects(local: PlaybackEffects, backup: BackupPlaybackEffects?): PlaybackEffects? {
        if (backup == null || local != PlaybackEffects()) return null
        return backup.toEffects().takeIf { it != local }
    }

    /**
     * The YouTube link to restore onto [local], or null to keep its own: only onto an episode
     * with no link choice of its own, and only a valid one.
     */
    fun restoredYouTubeLink(local: EpisodeEntity, backup: BackupEpisode): Pair<String?, YouTubeLinkSource>? {
        if (local.youtubeLinkSource != null) return null
        return when (val source = backup.youtubeLinkSource ?: return null) {
            YouTubeLinkSource.REMOVED -> null to source
            else -> backup.youtubeVideoId?.takeIf(YouTubeIds::isVideoId)?.let { it to source }
        }
    }

    /**
     * Whether a backed-up episode state should replace the local one: when the local episode
     * is untouched, or the backup's change is newer. An old backup's archived is handled separately
     * (it marks the episode played whichever side is newer, as archiving used to stick).
     */
    fun backupWins(local: EpisodeEntity, backup: BackupEpisode): Boolean {
        val localUntouched = local.playedState == PlayedState.UNPLAYED && local.positionMs == 0L
        val localChanged = maxOf(local.lastPlayedAt ?: 0, local.playedAt ?: 0)
        return localUntouched || backup.changedAt > localChanged
    }
}
