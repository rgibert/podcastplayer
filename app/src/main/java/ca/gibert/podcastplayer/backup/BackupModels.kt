package ca.gibert.podcastplayer.backup

import ca.gibert.podcastplayer.data.db.AutoAddMode
import ca.gibert.podcastplayer.data.db.EpisodeEntity
import ca.gibert.podcastplayer.data.db.EpisodeSort
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.db.PodcastSettingsEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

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
    val upNext: List<BackupEpisodeRef> = emptyList(),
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
    val speed: Float = 1.0f,
    val trimSilence: Boolean = false,
    val volumeBoost: Boolean = false,
    val skipIntroSec: Int = 0,
    val skipOutroSec: Int = 0,
    val autoDownload: Boolean = false,
    val autoAddToQueue: AutoAddMode = AutoAddMode.OFF,
    val notifyNewEpisodes: Boolean = true,
    val episodeSort: EpisodeSort = EpisodeSort.NEWEST_FIRST,
    val showArchived: Boolean = false,
) {
    fun toEntity(podcastId: Long) = PodcastSettingsEntity(
        podcastId = podcastId,
        effectsOverride = effectsOverride,
        speed = speed,
        trimSilence = trimSilence,
        volumeBoost = volumeBoost,
        skipIntroSec = skipIntroSec,
        skipOutroSec = skipOutroSec,
        autoDownload = autoDownload,
        autoAddToQueue = autoAddToQueue,
        notifyNewEpisodes = notifyNewEpisodes,
        episodeSort = episodeSort,
        showArchived = showArchived,
    )

    companion object {
        fun from(s: PodcastSettingsEntity) = BackupPodcastSettings(
            effectsOverride = s.effectsOverride,
            speed = s.speed,
            trimSilence = s.trimSilence,
            volumeBoost = s.volumeBoost,
            skipIntroSec = s.skipIntroSec,
            skipOutroSec = s.skipOutroSec,
            autoDownload = s.autoDownload,
            autoAddToQueue = s.autoAddToQueue,
            notifyNewEpisodes = s.notifyNewEpisodes,
            episodeSort = s.episodeSort,
            showArchived = s.showArchived,
        )
    }
}

@Serializable
data class BackupFolder(
    val name: String,
    val color: Int = 0,
    val feedUrls: List<String> = emptyList(),
)

@Serializable
data class BackupEpisodeRef(
    val feedUrl: String,
    val guid: String,
    val enclosureUrl: String = "",
)

@Serializable
data class BackupEpisode(
    val feedUrl: String,
    val guid: String,
    val enclosureUrl: String = "",
    val playedState: PlayedState = PlayedState.UNPLAYED,
    val positionMs: Long = 0,
    val lastPlayedAt: Long? = null,
    val playedAt: Long? = null,
    val archived: Boolean = false,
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
            archived = e.archived,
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
     * Whether a backed-up episode state should replace the local one: when the local episode
     * is untouched, or the backup's change is newer. Archived is handled separately (OR-ed).
     */
    fun backupWins(local: EpisodeEntity, backup: BackupEpisode): Boolean {
        val localUntouched = local.playedState == PlayedState.UNPLAYED && local.positionMs == 0L
        val localChanged = maxOf(local.lastPlayedAt ?: 0, local.playedAt ?: 0)
        return localUntouched || backup.changedAt > localChanged
    }
}
