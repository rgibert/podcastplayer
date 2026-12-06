package ca.gibert.podcastplayer.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.MediaMetadata
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.db.PodcastSettingsEntity
import ca.gibert.podcastplayer.data.settings.PlaybackEffects
import java.io.File

/** Builds playable media items from the database; prefers the downloaded file. */
@OptIn(UnstableApi::class)
class MediaItemFactory(private val db: AppDatabase) {
    suspend fun build(episodeId: Long): MediaItem? {
        val e = db.episodeDao().getWithPodcast(episodeId) ?: return null
        return build(e)
    }

    fun build(e: EpisodeWithPodcast): MediaItem {
        val uri = localFile(e)?.let(Uri::fromFile) ?: Uri.parse(e.episode.enclosureUrl)
        return item(e, uri)
    }

    /** The downloaded copy as a media item, or null while it isn't on disk yet. */
    suspend fun buildLocal(episodeId: Long): MediaItem? {
        val e = db.episodeDao().getWithPodcast(episodeId) ?: return null
        return localFile(e)?.let { item(e, Uri.fromFile(it)) }
    }

    private fun localFile(e: EpisodeWithPodcast): File? =
        e.download?.takeIf { e.isDownloaded }?.localPath?.let(::File)?.takeIf { it.exists() }

    private fun item(e: EpisodeWithPodcast, uri: Uri): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(e.episode.title)
            .setArtist(e.podcast.title)
            .setAlbumTitle(e.podcast.title)
            .setArtworkUri(e.artworkUrl?.let(Uri::parse))
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
            .build()
        return MediaItem.Builder()
            .setMediaId(e.episode.id.toString())
            .setUri(uri)
            .setMediaMetadata(metadata)
            .build()
    }

    companion object {
        /** True when [item] plays over the network rather than from a downloaded file. */
        fun isStream(item: MediaItem?): Boolean = isStreamUri(item?.localConfiguration?.uri?.toString())

        fun isStreamUri(uri: String?): Boolean {
            val scheme = uri?.substringBefore(':', "")?.lowercase() ?: return false
            return scheme == "http" || scheme == "https"
        }
    }

    /** Resume position, or the per-podcast intro skip for a fresh start. */
    suspend fun startPosition(episodeId: Long): Long {
        val e = db.episodeDao().get(episodeId) ?: return 0
        if (e.playedState == PlayedState.IN_PROGRESS && e.positionMs > 0) return e.positionMs
        val skip = db.podcastDao().getSettings(e.podcastId)?.skipIntroSec ?: 0
        return skip * 1000L
    }

    suspend fun podcastSettingsFor(episodeId: Long): PodcastSettingsEntity? {
        val e = db.episodeDao().get(episodeId) ?: return null
        return db.podcastDao().getSettings(e.podcastId)
    }

    /** Effects for an episode: the podcast override when enabled, else global. */
    fun resolveEffects(global: PlaybackEffects, podcast: PodcastSettingsEntity?): PlaybackEffects =
        if (podcast != null && podcast.effectsOverride) {
            PlaybackEffects(podcast.speed, podcast.trimSilence, podcast.volumeBoost)
        } else {
            global
        }
}
