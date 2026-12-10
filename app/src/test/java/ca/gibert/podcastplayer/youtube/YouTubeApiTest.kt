package ca.gibert.podcastplayer.youtube

import ca.gibert.podcastplayer.data.HttpStatusException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeApiTest {
    private val server = MockWebServer().apply { start() }
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; isLenient = true }
    private val api = YouTubeApi(OkHttpClient(), json, "KEY", server.url("/youtube/v3/"))

    @AfterTest
    fun tearDown() = server.shutdown()

    @Test
    fun parsesCommentThreadsAndSendsTheKeyInAHeader() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"nextPageToken":"NEXT","items":[{"id":"t1","snippet":{
                    "topLevelComment":{"id":"c1","snippet":{"authorDisplayName":"@ada","authorProfileImageUrl":"https://yt3.example/a.jpg",
                      "textDisplay":"Great one\nat 12:30","likeCount":42,"publishedAt":"2026-12-01T10:00:00Z","updatedAt":"2026-12-01T10:00:00Z"}},
                    "totalReplyCount":3},
                  "replies":{"comments":[
                    {"id":"r2","snippet":{"authorDisplayName":"B","textDisplay":"second","publishedAt":"2026-12-01T12:00:00Z","updatedAt":"2026-12-01T13:00:00Z"}},
                    {"id":"r1","snippet":{"authorDisplayName":"A","textDisplay":"first","publishedAt":"2026-12-01T11:00:00Z"}}
                  ]}}]}""",
            ),
        )
        val page = api.commentThreads("dQw4w9WgXcQ", CommentOrder.NEWEST)
        assertEquals("NEXT", page.nextPageToken)
        val thread = page.items.single()
        assertEquals("c1", thread.comment.id)
        assertEquals("@ada", thread.comment.author)
        assertEquals("Great one\nat 12:30", thread.comment.text)
        assertEquals(42, thread.comment.likeCount)
        assertFalse(thread.comment.edited)
        assertEquals(3, thread.totalReplyCount)
        assertEquals(listOf("r1", "r2"), thread.replies.map { it.id })
        assertTrue(thread.replies[1].edited)

        val request = server.takeRequest()
        assertEquals("KEY", request.getHeader("X-Goog-Api-Key"))
        val url = request.requestUrl!!
        assertNull(url.queryParameter("key"))
        assertEquals("/youtube/v3/commentThreads", url.encodedPath)
        assertEquals("dQw4w9WgXcQ", url.queryParameter("videoId"))
        assertEquals("time", url.queryParameter("order"))
        assertEquals("plainText", url.queryParameter("textFormat"))
    }

    @Test
    fun turnsApiErrorsIntoReasons() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(403).setBody(
                """{"error":{"code":403,"message":"The video identified by the videoId parameter has disabled comments.",
                   "errors":[{"message":"...","domain":"youtube.commentThread","reason":"commentsDisabled"}]}}""",
            ),
        )
        val e = assertFailsWith<YouTubeApiException> { api.commentThreads("dQw4w9WgXcQ", CommentOrder.TOP) }
        assertEquals("commentsDisabled", e.reason)
        assertEquals(403, (e.cause as HttpStatusException).code)
        assertTrue(e.isExpected)
        assertEquals("Comments are turned off for this video", e.message)
    }

    @Test
    fun unknownErrorsAreNotExpected() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("oops"))
        val e = assertFailsWith<YouTubeApiException> { api.video("dQw4w9WgXcQ") }
        assertNull(e.reason)
        assertFalse(e.isExpected)
    }

    @Test
    fun readsUploadsAndChannels() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"items":[
                    {"snippet":{"title":"Ep 1","publishedAt":"2026-12-02T00:00:00Z"},
                     "contentDetails":{"videoId":"dQw4w9WgXcQ","videoPublishedAt":"2026-12-01T00:00:00Z"}},
                    {"snippet":{"title":"Private video"},"contentDetails":{"videoId":"xxxxxxxxxxx"}}
                  ]}""",
            ),
        )
        server.enqueue(MockResponse().setBody("""{"items":[{"id":"UCaaaaaaaaaaaaaaaaaaaaaa","snippet":{"title":"The Show"}}]}"""))
        server.enqueue(MockResponse().setBody("""{"items":[]}"""))

        val uploads = api.uploads("UCaaaaaaaaaaaaaaaaaaaaaa")
        assertEquals(listOf(YouTubeVideo("dQw4w9WgXcQ", "Ep 1", 1_796_083_200_000L)), uploads.items)
        assertNull(uploads.nextPageToken)
        assertEquals("UUaaaaaaaaaaaaaaaaaaaaaa", server.takeRequest().requestUrl?.queryParameter("playlistId"))

        assertEquals(YouTubeChannel("UCaaaaaaaaaaaaaaaaaaaaaa", "The Show"), api.channel(ChannelRef.Handle("TheShow")))
        assertEquals("@TheShow", server.takeRequest().requestUrl?.queryParameter("forHandle"))

        assertNull(api.channel(ChannelRef.Username("nobody")))
    }

    @Test
    fun readsVideoCommentCount() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"items":[{"id":"dQw4w9WgXcQ","snippet":{"title":"T","channelTitle":"C"},"statistics":{"viewCount":"9","commentCount":"1234"}}]}""",
            ),
        )
        assertEquals(YouTubeVideoInfo("dQw4w9WgXcQ", "T", "C", 1234), api.video("dQw4w9WgXcQ"))
    }

    @Test
    fun noKeyMeansNoRequest() = runTest {
        val none = YouTubeApi(OkHttpClient(), json, "", server.url("/youtube/v3/"))
        assertFalse(none.isConfigured)
        assertFailsWith<YouTubeApiException> { none.video("dQw4w9WgXcQ") }
        assertEquals(0, server.requestCount)
    }
}
