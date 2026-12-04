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
import java.security.MessageDigest

@Serializable
data class PodcastIndexFeed(
    val id: Long = 0,
    val title: String = "",
    val url: String = "",
    val author: String? = null,
    val ownerName: String? = null,
    val description: String? = null,
    val image: String? = null,
    val artwork: String? = null,
    val episodeCount: Int? = null,
) {
    val artworkUrl: String? get() = artwork?.takeIf { it.isNotBlank() } ?: image?.takeIf { it.isNotBlank() }
    val displayAuthor: String? get() = author?.takeIf { it.isNotBlank() } ?: ownerName?.takeIf { it.isNotBlank() }

    fun toDiscovered() = DiscoveredPodcast(
        id = "podcastindex:$id",
        title = title,
        feedUrl = url,
        author = displayAuthor,
        artworkUrl = artworkUrl,
    )
}

@Serializable
private data class FeedsResponse(
    val status: String? = null,
    val feeds: List<PodcastIndexFeed> = emptyList(),
    val description: String? = null,
)

class PodcastIndexException(message: String) : IOException(message)

/**
 * Minimal Podcast Index client (https://podcastindex-org.github.io/docs-api/).
 * Discovery only: episodes always come from the feed itself.
 */
class PodcastIndexApi(
    private val client: OkHttpClient,
    private val json: Json,
    private val apiKey: String,
    private val apiSecret: String,
    private val userAgent: String,
    private val baseUrl: HttpUrl = "https://api.podcastindex.org/api/1.0/".toHttpUrl(),
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
) : PodcastDirectory {
    override val displayName: String = "Podcast Index"

    val isConfigured: Boolean get() = apiKey.isNotBlank() && apiSecret.isNotBlank()

    suspend fun searchFeeds(term: String, max: Int = 40): List<PodcastIndexFeed> {
        val url = baseUrl.newBuilder()
            .addPathSegments("search/byterm")
            .addQueryParameter("q", term)
            .addQueryParameter("max", max.toString())
            .build()
        return json.decodeFromString(FeedsResponse.serializer(), get(url)).feeds
            .filter { it.url.isNotBlank() }
    }

    suspend fun trendingFeeds(max: Int = 30, lang: String? = "en"): List<PodcastIndexFeed> {
        val url = baseUrl.newBuilder()
            .addPathSegments("podcasts/trending")
            .addQueryParameter("max", max.toString())
            .apply { if (lang != null) addQueryParameter("lang", lang) }
            .build()
        return json.decodeFromString(FeedsResponse.serializer(), get(url)).feeds
            .filter { it.url.isNotBlank() }
    }

    override suspend fun search(term: String): List<DiscoveredPodcast> = searchFeeds(term).map { it.toDiscovered() }

    override suspend fun trending(): List<DiscoveredPodcast> = trendingFeeds().map { it.toDiscovered() }

    private suspend fun get(url: HttpUrl): String = withContext(Dispatchers.IO) {
        if (!isConfigured) throw PodcastIndexException("Podcast Index API key not configured")
        val request = Request.Builder()
            .url(url)
            .apply { authHeaders().forEach { (k, v) -> header(k, v) } }
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw PodcastIndexException("Podcast Index error ${response.code}")
            }
            body
        }
    }

    internal fun authHeaders(): Map<String, String> {
        val date = clock().toString()
        return mapOf(
            "User-Agent" to userAgent,
            "X-Auth-Key" to apiKey,
            "X-Auth-Date" to date,
            "Authorization" to sha1Hex(apiKey + apiSecret + date),
        )
    }

    companion object {
        fun sha1Hex(input: String): String =
            MessageDigest.getInstance("SHA-1")
                .digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
