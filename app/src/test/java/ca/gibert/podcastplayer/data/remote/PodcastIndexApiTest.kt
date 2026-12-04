package ca.gibert.podcastplayer.data.remote

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class PodcastIndexApiTest {
    @Test
    fun sha1MatchesKnownValue() {
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", PodcastIndexApi.sha1Hex("abc"))
    }

    @Test
    fun signsRequestsAndParsesSearch() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody(
                """{"status":"true","feeds":[
                    {"id":1,"title":"Show","url":"https://s.example/feed","author":"A","artwork":"https://s.example/a.jpg","extra":1},
                    {"id":2,"title":"No url","url":""}
                ],"count":2}""",
            ),
        )
        server.start()
        val api = PodcastIndexApi(
            client = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true },
            apiKey = "KEY",
            apiSecret = "SECRET",
            userAgent = "Test/1.0",
            baseUrl = server.url("/api/1.0/"),
            clock = { 1700000000L },
        )
        val results = api.search("show")
        assertEquals(1, results.size)
        assertEquals("https://s.example/a.jpg", results[0].artworkUrl)
        assertEquals("https://s.example/feed", results[0].feedUrl)
        assertEquals("A", results[0].author)

        val req = server.takeRequest()
        assertEquals("/api/1.0/search/byterm?q=show&max=40", req.path)
        assertEquals("KEY", req.getHeader("X-Auth-Key"))
        assertEquals("1700000000", req.getHeader("X-Auth-Date"))
        assertEquals(PodcastIndexApi.sha1Hex("KEYSECRET1700000000"), req.getHeader("Authorization"))
        assertEquals("Test/1.0", req.getHeader("User-Agent"))
        server.shutdown()
    }

    @Test
    fun unconfiguredWhenKeysMissing() {
        val api = PodcastIndexApi(OkHttpClient(), Json, "", "", "ua")
        assertFalse(api.isConfigured)
    }
}
