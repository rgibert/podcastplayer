package ca.gibert.podcastplayer.youtube

import ca.gibert.podcastplayer.data.HttpStatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.time.OffsetDateTime

/**
 * An error answer from the YouTube Data API. [reason] is the API's own, e.g. `commentsDisabled`,
 * `quotaExceeded`, `videoNotFound`. The HTTP status is in the cause, for [ca.gibert.podcastplayer.monitoring.ErrorReports].
 */
class YouTubeApiException(val code: Int, val reason: String?, message: String) :
    IOException(message, HttpStatusException(code)) {

    /** Errors that are about the video or the shared quota, not a bug: shown to the user, not reported. */
    val isExpected: Boolean get() = reason in EXPECTED_REASONS

    companion object {
        val EXPECTED_REASONS = setOf(
            "commentsDisabled", "videoNotFound", "quotaExceeded", "rateLimitExceeded", "dailyLimitExceeded",
            "forbidden", "channelNotFound", "playlistNotFound", "processingFailure",
        )
    }
}

data class YouTubeChannel(val id: String, val title: String)

data class YouTubeVideoInfo(
    val id: String,
    val title: String,
    val channelTitle: String?,
    /** Null when YouTube doesn't give one (comments turned off, or hidden). */
    val commentCount: Long?,
)

data class YouTubeComment(
    val id: String,
    val author: String,
    val authorImageUrl: String?,
    /** Plain text, with line breaks. */
    val text: String,
    val likeCount: Long,
    /** Epoch millis. */
    val publishedAt: Long,
    val edited: Boolean,
)

data class YouTubeThread(
    val comment: YouTubeComment,
    val totalReplyCount: Int,
    /** The first few replies, as the list call includes them; may be fewer than [totalReplyCount]. */
    val replies: List<YouTubeComment>,
)

data class YouTubePage<T>(val items: List<T>, val nextPageToken: String?)

enum class CommentOrder(val apiValue: String) { TOP("relevance"), NEWEST("time") }

/**
 * Read-only YouTube Data API v3 client (https://developers.google.com/youtube/v3). Needs only an
 * API key, which is sent in a header rather than the URL so it never shows up in logs or Sentry
 * breadcrumbs. Every call here costs 1 unit of the key's daily quota.
 */
class YouTubeApi(
    private val client: OkHttpClient,
    private val json: Json,
    private val apiKey: String,
    private val baseUrl: HttpUrl = "https://www.googleapis.com/youtube/v3/".toHttpUrl(),
) {
    val isConfigured: Boolean get() = apiKey.isNotBlank()

    /** The channel [ref] names, or null when there's no such channel. */
    suspend fun channel(ref: ChannelRef): YouTubeChannel? {
        val url = endpoint("channels") {
            addQueryParameter("part", "snippet")
            when (ref) {
                is ChannelRef.Id -> addQueryParameter("id", ref.id)
                is ChannelRef.Handle -> addQueryParameter("forHandle", "@" + ref.handle)
                is ChannelRef.Username -> addQueryParameter("forUsername", ref.name)
            }
        }
        val item = decode<ListResponse<ChannelItem>>(get(url)).items.firstOrNull() ?: return null
        return YouTubeChannel(item.id, item.snippet?.title ?: item.id)
    }

    /** One page (up to 50) of a channel's uploads, newest first. */
    suspend fun uploads(channelId: String, pageToken: String? = null): YouTubePage<YouTubeVideo> {
        val url = endpoint("playlistItems") {
            addQueryParameter("part", "snippet,contentDetails")
            addQueryParameter("playlistId", YouTubeIds.uploadsPlaylist(channelId))
            addQueryParameter("maxResults", "50")
            pageToken?.let { addQueryParameter("pageToken", it) }
        }
        val page = decode<ListResponse<PlaylistItem>>(get(url))
        val videos = page.items.mapNotNull { item ->
            val id = item.contentDetails?.videoId?.takeIf(YouTubeIds::isVideoId) ?: return@mapNotNull null
            val published = parseDate(item.contentDetails?.videoPublishedAt) ?: parseDate(item.snippet?.publishedAt)
                ?: return@mapNotNull null
            YouTubeVideo(id, item.snippet?.title.orEmpty(), published)
        }
        return YouTubePage(videos, page.nextPageToken)
    }

    /** The video's title, channel and comment count, or null when it doesn't exist (or is private). */
    suspend fun video(videoId: String): YouTubeVideoInfo? {
        val url = endpoint("videos") {
            addQueryParameter("part", "snippet,statistics")
            addQueryParameter("id", videoId)
        }
        val item = decode<ListResponse<VideoItem>>(get(url)).items.firstOrNull() ?: return null
        return YouTubeVideoInfo(
            id = item.id,
            title = item.snippet?.title.orEmpty(),
            channelTitle = item.snippet?.channelTitle,
            commentCount = item.statistics?.commentCount?.toLongOrNull(),
        )
    }

    /** One page of top-level comments, each with its first few replies. */
    suspend fun commentThreads(videoId: String, order: CommentOrder, pageToken: String? = null): YouTubePage<YouTubeThread> {
        val url = endpoint("commentThreads") {
            addQueryParameter("part", "snippet,replies")
            addQueryParameter("videoId", videoId)
            addQueryParameter("maxResults", "20")
            addQueryParameter("order", order.apiValue)
            addQueryParameter("textFormat", "plainText")
            pageToken?.let { addQueryParameter("pageToken", it) }
        }
        val page = decode<ListResponse<ThreadItem>>(get(url))
        val threads = page.items.mapNotNull { item ->
            val top = item.snippet?.topLevelComment?.toComment() ?: return@mapNotNull null
            YouTubeThread(
                comment = top,
                totalReplyCount = item.snippet?.totalReplyCount ?: 0,
                // The API lists included replies newest first; show them oldest first, like YouTube.
                replies = item.replies?.comments.orEmpty().mapNotNull { it.toComment() }.sortedBy { it.publishedAt },
            )
        }
        return YouTubePage(threads, page.nextPageToken)
    }

    /** One page (up to 50) of the replies to a top-level comment. */
    suspend fun replies(parentId: String, pageToken: String? = null): YouTubePage<YouTubeComment> {
        val url = endpoint("comments") {
            addQueryParameter("part", "snippet")
            addQueryParameter("parentId", parentId)
            addQueryParameter("maxResults", "50")
            addQueryParameter("textFormat", "plainText")
            pageToken?.let { addQueryParameter("pageToken", it) }
        }
        val page = decode<ListResponse<CommentItem>>(get(url))
        return YouTubePage(page.items.mapNotNull { it.toComment() }, page.nextPageToken)
    }

    private fun endpoint(path: String, build: HttpUrl.Builder.() -> Unit): HttpUrl =
        baseUrl.newBuilder().addPathSegment(path).apply(build).build()

    private inline fun <reified T> decode(body: String): T = json.decodeFromString(body)

    private suspend fun get(url: HttpUrl): String = withContext(Dispatchers.IO) {
        if (!isConfigured) throw YouTubeApiException(0, "noKey", "No YouTube API key in this build")
        val request = Request.Builder()
            .url(url)
            .header("X-Goog-Api-Key", apiKey)
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw errorFor(response.code, body)
            body
        }
    }

    private fun errorFor(code: Int, body: String): YouTubeApiException {
        val error = runCatching { json.decodeFromString<ErrorResponse>(body).error }.getOrNull()
        val reason = error?.errors?.firstOrNull()?.reason
        val message = when (reason) {
            "commentsDisabled" -> "Comments are turned off for this video"
            "videoNotFound" -> "The video wasn't found"
            "quotaExceeded", "dailyLimitExceeded" -> "Today's YouTube quota is used up; try again tomorrow"
            "rateLimitExceeded" -> "YouTube is busy; try again in a moment"
            else -> "YouTube error $code" + (reason?.let { " ($it)" } ?: "")
        }
        return YouTubeApiException(code, reason, message)
    }

    // ---- Wire format ----

    @Serializable
    private data class ListResponse<T>(val items: List<T> = emptyList(), val nextPageToken: String? = null)

    @Serializable
    private data class ChannelItem(val id: String, val snippet: Titled? = null)

    @Serializable
    private data class Titled(val title: String? = null, val channelTitle: String? = null, val publishedAt: String? = null)

    @Serializable
    private data class PlaylistItem(val snippet: Titled? = null, val contentDetails: PlaylistContent? = null)

    @Serializable
    private data class PlaylistContent(val videoId: String? = null, val videoPublishedAt: String? = null)

    @Serializable
    private data class VideoItem(val id: String, val snippet: Titled? = null, val statistics: VideoStats? = null)

    @Serializable
    private data class VideoStats(val commentCount: String? = null)

    @Serializable
    private data class ThreadItem(val snippet: ThreadSnippet? = null, val replies: Replies? = null)

    @Serializable
    private data class ThreadSnippet(val topLevelComment: CommentItem? = null, val totalReplyCount: Int = 0)

    @Serializable
    private data class Replies(val comments: List<CommentItem> = emptyList())

    @Serializable
    private data class CommentItem(val id: String = "", val snippet: CommentSnippet? = null) {
        fun toComment(): YouTubeComment? {
            val s = snippet ?: return null
            val published = parseDate(s.publishedAt) ?: return null
            return YouTubeComment(
                id = id,
                author = s.authorDisplayName.orEmpty(),
                authorImageUrl = s.authorProfileImageUrl?.takeIf { it.isNotBlank() },
                text = s.textDisplay.orEmpty(),
                likeCount = s.likeCount,
                publishedAt = published,
                edited = s.updatedAt != null && s.updatedAt != s.publishedAt,
            )
        }
    }

    @Serializable
    private data class CommentSnippet(
        val authorDisplayName: String? = null,
        val authorProfileImageUrl: String? = null,
        val textDisplay: String? = null,
        val likeCount: Long = 0,
        val publishedAt: String? = null,
        val updatedAt: String? = null,
    )

    @Serializable
    private data class ErrorResponse(val error: ErrorBody? = null)

    @Serializable
    private data class ErrorBody(val code: Int = 0, val message: String? = null, val errors: List<ErrorDetail> = emptyList())

    @Serializable
    private data class ErrorDetail(val reason: String? = null)

    companion object {
        internal fun parseDate(raw: String?): Long? =
            raw?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
    }
}
