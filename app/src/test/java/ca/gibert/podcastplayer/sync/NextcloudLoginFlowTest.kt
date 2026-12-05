package ca.gibert.podcastplayer.sync

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals

class NextcloudLoginFlowTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun startsFlowAndPollsUntilTheUserHasSignedIn() = runTest {
        val server = MockWebServer()
        server.start()
        val poll = server.url("/login/v2/poll")
        server.enqueue(
            MockResponse().setBody("""{"poll":{"token":"tok","endpoint":"$poll"},"login":"https://cloud.example/login/v2/flow/abc"}"""),
        )
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody("""{"server":"https://cloud.example","loginName":"ann","appPassword":"app-pw"}"""))

        val flow = NextcloudLoginFlow(OkHttpClient(), json)
        val login = flow.start(server.url("/").toString())
        assertEquals("https://cloud.example/login/v2/flow/abc", login.loginUrl)
        assertEquals("/index.php/login/v2", server.takeRequest().path)

        val creds = flow.await(login, intervalMs = 1)
        assertEquals(NextcloudCredentials("https://cloud.example", "ann", "app-pw"), creds)
        val firstPoll = server.takeRequest()
        assertEquals("/login/v2/poll", firstPoll.path)
        assertEquals("token=tok", firstPoll.body.readUtf8())
        server.shutdown()
    }
}
