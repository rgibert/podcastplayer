package ca.gibert.podcastplayer.data.remote

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class ITunesSearchApiTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

    private fun api(server: MockWebServer, country: String = "CA") = ITunesSearchApi(
        client = OkHttpClient(),
        json = json,
        userAgent = "Test/1.0",
        country = country,
        searchBaseUrl = server.url("/itunes/"),
        chartsBaseUrl = server.url("/charts/"),
    )

    @Test
    fun searchParsesResultsAndSkipsShowsWithoutFeed() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody(
                """{"resultCount":3,"results":[
                    {"wrapperType":"track","kind":"podcast","collectionId":173001861,"collectionName":"Dan Carlin's Hardcore History",
                     "artistName":"Dan Carlin","feedUrl":"https://feeds.example/dchh","artworkUrl100":"https://a.example/100.jpg",
                     "artworkUrl600":"https://a.example/600.jpg","trackCount":20},
                    {"collectionId":2,"collectionName":"No feed"},
                    {"collectionId":3,"collectionName":"Small art","feedUrl":"https://feeds.example/s","artworkUrl100":"https://a.example/s100.jpg"}
                ]}""",
            ),
        )
        server.start()
        val results = api(server).search("hardcore history")

        assertEquals(2, results.size)
        assertEquals("https://feeds.example/dchh", results[0].feedUrl)
        assertEquals("Dan Carlin", results[0].author)
        assertEquals("https://a.example/600.jpg", results[0].artworkUrl)
        assertEquals("https://a.example/s100.jpg", results[1].artworkUrl)
        assertNull(results[1].author)

        val req = server.takeRequest()
        assertEquals(
            "/itunes/search?media=podcast&entity=podcast&term=hardcore%20history&country=ca&limit=40",
            req.path,
        )
        assertEquals("Test/1.0", req.getHeader("User-Agent"))
        server.shutdown()
    }

    @Test
    fun trendingResolvesChartIdsInChartOrder() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody(
                """{"feed":{"title":"Top Shows","results":[
                    {"id":"20","name":"Second in lookup","artistName":"B"},
                    {"id":"10","name":"First in lookup","artistName":"A"},
                    {"id":"bogus"}
                ]}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"resultCount":2,"results":[
                    {"collectionId":10,"collectionName":"Ten","feedUrl":"https://f.example/10"},
                    {"collectionId":20,"collectionName":"Twenty","feedUrl":"https://f.example/20"}
                ]}""",
            ),
        )
        server.start()
        val results = api(server).trending()

        assertEquals(listOf("Twenty", "Ten"), results.map { it.title })
        assertEquals("/charts/ca/podcasts/top/30/podcasts.json", server.takeRequest().path)
        assertEquals("/itunes/lookup?id=20%2C10&entity=podcast&country=ca", server.takeRequest().path)
        server.shutdown()
    }

    @Test
    fun invalidCountryFallsBackToUs() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"results":[]}"""))
        server.start()
        api(server, country = "").search("x")
        assertEquals(true, server.takeRequest().path!!.contains("country=us"))
        server.shutdown()
    }

    @Test
    fun usesPodcastIndexOnlyWhenConfigured() {
        val itunes = ITunesSearchApi(OkHttpClient(), json, "ua", "ca")
        val unconfigured = PodcastIndexApi(OkHttpClient(), json, "", "", "ua")
        val configured = PodcastIndexApi(OkHttpClient(), json, "k", "s", "ua")
        assertSame(itunes, selectDirectory(unconfigured, itunes))
        assertSame(configured, selectDirectory(configured, itunes))
    }
}
