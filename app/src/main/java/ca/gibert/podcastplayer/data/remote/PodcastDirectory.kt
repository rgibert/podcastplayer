package ca.gibert.podcastplayer.data.remote

/** A show found through a directory. Episodes always come from [feedUrl] itself. */
data class DiscoveredPodcast(
    /** Directory-specific id, only used as a stable list key. */
    val id: String,
    val title: String,
    val feedUrl: String,
    val author: String? = null,
    val artworkUrl: String? = null,
)

/** A podcast directory used for discovery (search and trending) only. */
interface PodcastDirectory {
    /** Shown in the UI, e.g. "Apple Podcasts". */
    val displayName: String

    suspend fun search(term: String): List<DiscoveredPodcast>

    suspend fun trending(): List<DiscoveredPodcast>
}

/**
 * Picks the directory to use: Podcast Index when this build has its API
 * credentials, otherwise the keyless Apple directory.
 */
fun selectDirectory(podcastIndex: PodcastIndexApi, itunes: ITunesSearchApi): PodcastDirectory =
    if (podcastIndex.isConfigured) podcastIndex else itunes
