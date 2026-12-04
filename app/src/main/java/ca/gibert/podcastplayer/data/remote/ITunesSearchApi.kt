package ca.gibert.podcastplayer.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

@Serializable
internal data class ITunesPodcast(
    val collectionId: Long = 0,
    val collectionName: String = "",
    val artistName: String? = null,
    val feedUrl: String? = null,
    val artworkUrl600: String? = null,
    val artworkUrl100: String? = null,
) {
    fun toDiscovered(): DiscoveredPodcast? {
        val feed = feedUrl?.takeIf { it.isNotBlank() } ?: return null
        return DiscoveredPodcast(
            id = "itunes:$collectionId",
            title = collectionName,
            feedUrl = feed,
            author = artistName?.takeIf { it.isNotBlank() },
            artworkUrl = artworkUrl600?.takeIf { it.isNotBlank() } ?: artworkUrl100?.takeIf { it.isNotBlank() },
        )
    }
}

@Serializable
internal data class ITunesResponse(val results: List<ITunesPodcast> = emptyList())

@Serializable
internal data class TopChartEntry(val id: String = "")

@Serializable
internal data class TopChartFeed(val results: List<TopChartEntry> = emptyList())

@Serializable
internal data class TopChartResponse(val feed: TopChartFeed = TopChartFeed())

class ITunesSearchException(message: String) : IOException(message)

/**
 * Apple's public iTunes Search API (no key, no account). Search returns each
 * show's RSS feed URL. Trending is Apple's top-podcasts chart, resolved to feed
 * URLs with one batched lookup call.
 */
class ITunesSearchApi(
    private val client: OkHttpClient,
    private val json: Json,
    private val userAgent: String,
    /** Two-letter store country, e.g. "ca". */
    private val country: String,
    private val searchBaseUrl: HttpUrl = "https://itunes.apple.com/".toHttpUrl(),
    private val chartsBaseUrl: HttpUrl = "https://rss.marketingtools.apple.com/api/v2/".toHttpUrl(),
) : PodcastDirectory {
    override val displayName: String = "Apple Podcasts"

    private val store: String = country.lowercase().takeIf { it.length == 2 && it.all(Char::isLetter) } ?: "us"

    override suspend fun search(term: String): List<DiscoveredPodcast> {
        val url = searchBaseUrl.newBuilder()
            .addPathSegment("search")
            .addQueryParameter("media", "podcast")
            .addQueryParameter("entity", "podcast")
            .addQueryParameter("term", term)
            .addQueryParameter("country", store)
            .addQueryParameter("limit", "40")
            .build()
        return json.decodeFromString(ITunesResponse.serializer(), get(url)).results
            .mapNotNull { it.toDiscovered() }
    }

    override suspend fun trending(): List<DiscoveredPodcast> {
        val chartUrl = chartsBaseUrl.newBuilder()
            .addPathSegments("$store/podcasts/top/30/podcasts.json")
            .build()
        val ids = json.decodeFromString(TopChartResponse.serializer(), get(chartUrl)).feed.results
            .map { it.id }
            .filter { it.isNotBlank() && it.all(Char::isDigit) }
        if (ids.isEmpty()) return emptyList()

        val lookupUrl = searchBaseUrl.newBuilder()
            .addPathSegment("lookup")
            .addQueryParameter("id", ids.joinToString(","))
            .addQueryParameter("entity", "podcast")
            .addQueryParameter("country", store)
            .build()
        val byId = json.decodeFromString(ITunesResponse.serializer(), get(lookupUrl)).results
            .associateBy { it.collectionId.toString() }
        // Keep chart order; lookup does not guarantee it.
        return ids.mapNotNull { byId[it]?.toDiscovered() }
    }

    private suspend fun get(url: HttpUrl): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", userAgent).build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw ITunesSearchException("Apple Podcasts error ${response.code}")
            body
        }
    }
}
