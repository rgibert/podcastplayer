package ca.gibert.podcastplayer.sync

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GpodderClientTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; isLenient = true }

    private fun client(server: MockWebServer, provider: SyncProviderType, path: String = "/") = GpodderClient(
        OkHttpClient(),
        json,
        SyncAccount(provider, server.url(path).toString(), "ann@example", "pw", "podcastplayer-abc"),
    )

    @Test
    fun gpodderUsesApiV2PathsAndBasicAuth() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"add":["https://a/feed"],"remove":[],"timestamp":1000}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"actions":[{"podcast":"https://a/feed","episode":"https://a/1.mp3","action":"play",
                   "timestamp":"2009-12-12T09:00:00","started":0,"position":10,"total":20}],"timestamp":1001}""",
            ),
        )
        server.enqueue(MockResponse().setBody("""{"timestamp":1002,"update_urls":[]}"""))
        server.start()
        val c = client(server, SyncProviderType.GPODDER, "/sub/")

        val subs = c.subscriptionChanges(since = 5)
        assertEquals(listOf("https://a/feed"), subs.add)
        assertEquals(1000, subs.timestamp)
        val r1 = server.takeRequest()
        assertEquals("/sub/api/2/subscriptions/ann@example/podcastplayer-abc.json?since=5", r1.path)
        assertEquals(Credentials.basic("ann@example", "pw"), r1.getHeader("Authorization"))

        val actions = c.episodeActions(since = 7)
        assertEquals(10L, actions.actions.single().position)
        assertEquals("/sub/api/2/episodes/ann@example.json?since=7&aggregated=true", server.takeRequest().path)

        c.uploadEpisodeActions(listOf(GpodderEpisodeAction("https://a/feed", "https://a/1.mp3", action = "new", timestamp = "2009-12-12T09:00:00")))
        val r3 = server.takeRequest()
        assertEquals("POST", r3.method)
        assertEquals("/sub/api/2/episodes/ann@example.json", r3.path)
        assertTrue(r3.body.readUtf8().startsWith("[{"))
        server.shutdown()
    }

    @Test
    fun gpodderVerifyLogsInAndRegistersDevice() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse())
        server.enqueue(MockResponse())
        server.start()
        client(server, SyncProviderType.GPODDER).verify()
        assertEquals("/api/2/auth/ann@example/login.json", server.takeRequest().path)
        val device = server.takeRequest()
        assertEquals("/api/2/devices/ann@example/podcastplayer-abc.json", device.path)
        assertTrue("\"type\":\"mobile\"" in device.body.readUtf8())
        server.shutdown()
    }

    @Test
    fun nextcloudUsesGpodderSyncAppPaths() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse())
        server.enqueue(MockResponse().setBody("""{"add":[],"remove":["https://b/feed"],"timestamp":77}"""))
        server.enqueue(MockResponse().setBody("""{"actions":[],"timestamp":78}"""))
        server.start()
        val c = client(server, SyncProviderType.NEXTCLOUD)

        c.uploadSubscriptions(add = listOf("https://a/feed"), remove = emptyList())
        val up = server.takeRequest()
        assertEquals("/index.php/apps/gpoddersync/subscription_change/create", up.path)
        assertEquals("true", up.getHeader("OCS-APIRequest"))
        assertEquals("""{"add":["https://a/feed"],"remove":[]}""", up.body.readUtf8())

        assertEquals(listOf("https://b/feed"), c.subscriptionChanges(3).remove)
        assertEquals("/index.php/apps/gpoddersync/subscriptions?since=3", server.takeRequest().path)

        assertEquals(78, c.episodeActions(4).timestamp)
        assertEquals("/index.php/apps/gpoddersync/episode_action?since=4", server.takeRequest().path)

        // Nextcloud has no device registration.
        c.registerDevice()
        assertEquals(3, server.requestCount)
        server.shutdown()
    }

    @Test
    fun rejectedCredentialsAreAnAuthError() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401))
        server.start()
        assertFailsWith<SyncAuthException> { client(server, SyncProviderType.GPODDER).subscriptionChanges(0) }
        server.shutdown()
    }

    @Test
    fun normalizesServerAddresses() {
        assertEquals("https://gpodder.net/", GpodderClient.normalizeServerUrl(" gpodder.net/ ").toString())
        assertEquals("http://10.0.0.2:8080/me", GpodderClient.normalizeServerUrl("http://10.0.0.2:8080/me/").toString())
        assertNull(GpodderClient.normalizeServerUrl(""))
        assertNull(GpodderClient.normalizeServerUrl("   "))
    }
}
