package ca.gibert.podcastplayer.data.feed

import ca.gibert.podcastplayer.data.HttpStatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

sealed interface FetchResult {
    data object NotModified : FetchResult
    data class Fetched(
        val feed: ParsedFeed,
        val etag: String?,
        val lastModified: String?,
    ) : FetchResult
}

/** Downloads and parses feeds, using conditional GETs when validators are known. */
class FeedFetcher(
    private val client: OkHttpClient,
    private val parser: RssParser,
) {
    suspend fun fetch(url: String, etag: String? = null, lastModified: String? = null): FetchResult =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/rss+xml, application/xml;q=0.9, text/xml;q=0.8, */*;q=0.5")
                .apply {
                    etag?.let { header("If-None-Match", it) }
                    lastModified?.let { header("If-Modified-Since", it) }
                }
                .build()
            client.newCall(request).execute().use { response ->
                if (response.code == 304) return@withContext FetchResult.NotModified
                if (!response.isSuccessful) throw HttpStatusException(response.code, "Feed returned HTTP ${response.code}")
                val body = response.body ?: throw IOException("Feed was empty")
                val charset = body.contentType()?.charset()?.name()
                val feed = body.byteStream().use { parser.parse(it, charset) }
                FetchResult.Fetched(feed, response.header("ETag"), response.header("Last-Modified"))
            }
        }
}
