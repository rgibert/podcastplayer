package ca.gibert.podcastplayer.youtube

import ca.gibert.podcastplayer.data.HttpStatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.time.OffsetDateTime

/** A video on a channel, as matching needs it. */
data class YouTubeVideo(
    val id: String,
    val title: String,
    /** Epoch millis. */
    val publishedAt: Long,
)

/** A channel's uploads feed: its name and latest videos. */
data class ChannelUploads(val title: String?, val videos: List<YouTubeVideo>)

/**
 * A channel's public uploads feed (`/feeds/videos.xml`): the latest 15 videos, with no API key
 * and no quota. Used to keep channel matches up to date after each refresh.
 */
class YouTubeChannelFeed(
    private val client: OkHttpClient,
    private val newParser: () -> XmlPullParser,
    private val baseUrl: HttpUrl = "https://www.youtube.com/feeds/videos.xml".toHttpUrl(),
) {
    suspend fun latest(channelId: String): ChannelUploads = withContext(Dispatchers.IO) {
        val url = baseUrl.newBuilder().addQueryParameter("channel_id", channelId).build()
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code)
            val body = response.body ?: throw HttpStatusException(response.code)
            parse(body.byteStream(), newParser())
        }
    }

    companion object {
        private const val ATOM = "http://www.w3.org/2005/Atom"
        private const val YT = "http://www.youtube.com/xml/schemas/2015"

        /** Parses the Atom uploads feed; entries without an id are skipped. */
        fun parse(input: InputStream, parser: XmlPullParser): ChannelUploads {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(input, null)
            val videos = mutableListOf<YouTubeVideo>()
            var channelTitle: String? = null
            var inEntry = false
            var id: String? = null
            var title: String? = null
            var published: Long? = null
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                val ns = parser.namespace.orEmpty()
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> when {
                        ns == ATOM && parser.name == "entry" -> {
                            inEntry = true
                            id = null
                            title = null
                            published = null
                        }
                        !inEntry -> if (ns == ATOM && parser.name == "title" && parser.depth == 2) {
                            channelTitle = parser.nextText().trim().takeIf { it.isNotEmpty() }
                        }
                        ns == YT && parser.name == "videoId" -> id = parser.nextText().trim()
                        ns == ATOM && parser.name == "title" && parser.depth == 3 -> title = parser.nextText().trim()
                        ns == ATOM && parser.name == "published" -> published = parseDate(parser.nextText())
                    }
                    XmlPullParser.END_TAG -> if (ns == ATOM && parser.name == "entry") {
                        inEntry = false
                        val videoId = id?.takeIf(YouTubeIds::isVideoId)
                        if (videoId != null && title != null && published != null) {
                            videos += YouTubeVideo(videoId, title!!, published!!)
                        }
                    }
                }
            }
            return ChannelUploads(channelTitle, videos)
        }

        internal fun parseDate(raw: String?): Long? =
            raw?.trim()?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
    }
}
