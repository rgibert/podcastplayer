package ca.gibert.podcastplayer.monitoring

import ca.gibert.podcastplayer.data.HttpStatusException
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ErrorReportsTest {
    private class Captured(val e: Throwable, val tags: Map<String, String>, val fingerprint: List<String>?)

    private val captured = mutableListOf<Captured>()
    private val breadcrumbs = mutableListOf<String>()
    private var now = 0L

    @BeforeTest
    fun setUp() {
        ErrorReports.reset()
        ErrorReports.clock = { now }
        ErrorReports.sink = object : ErrorReports.Sink {
            override fun breadcrumb(category: String, message: String) {
                breadcrumbs += "$category: $message"
            }

            override fun capture(e: Throwable, tags: Map<String, String>, fingerprint: List<String>?) {
                captured += Captured(e, tags, fingerprint)
            }
        }
    }

    @AfterTest
    fun tearDown() {
        ErrorReports.reset()
        ErrorReports.clock = { System.nanoTime() / 1_000_000 }
        ErrorReports.sink = ErrorReports.SentrySink
    }

    @Test
    fun reportsNonNetworkErrorsEveryTimeWithDefaultGrouping() {
        repeat(3) { ErrorReports.handled(IllegalStateException("boom"), "download") }
        assertEquals(3, captured.size)
        assertNull(captured[0].fingerprint)
        assertEquals("other", captured[0].tags["error_kind"])
        assertEquals("download", captured[0].tags["feature"])
        assertEquals("true", captured[0].tags["handled"])
    }

    @Test
    fun throttlesRepeatedNetworkErrorsPerHost() {
        ErrorReports.handled(ConnectException(), "feed_refresh", "https://a.example/rss")
        ErrorReports.handled(ConnectException(), "feed_refresh", "https://a.example/rss")
        ErrorReports.handled(ConnectException(), "feed_refresh", "https://b.example/rss")
        assertEquals(listOf("a.example", "b.example"), captured.map { it.tags["host"] })
        assertEquals(3, breadcrumbs.size)

        now += ErrorReports.NETWORK_THROTTLE_MS
        ErrorReports.handled(ConnectException(), "feed_refresh", "https://a.example/rss")
        assertEquals(3, captured.size)
    }

    @Test
    fun groupsNetworkErrorsByFeatureTypeAndStatus() {
        ErrorReports.handled(HttpStatusException(404), "feed_refresh", "https://a.example/rss")
        val c = captured.single()
        assertEquals(listOf("handled", "feed_refresh", "HttpStatusException", "404"), c.fingerprint)
        assertEquals("404", c.tags["http_status"])
        assertEquals("network", c.tags["error_kind"])
    }

    @Test
    fun onlySendsTheHost() {
        ErrorReports.handled(IllegalStateException(), "subscribe", "https://Private.Example/feed?token=secret")
        assertEquals("private.example", captured.single().tags["host"])
        assertFalse(captured.single().tags.values.any { "secret" in it })
    }

    @Test
    fun ignoresCancellation() {
        ErrorReports.handled(CancellationException("gone"), "download")
        assertTrue(captured.isEmpty())
        assertTrue(breadcrumbs.isEmpty())
    }

    @Test
    fun detectsWrappedNetworkErrorsAndStatus() {
        val wrapped = RuntimeException("outer", IOException("mid", HttpStatusException(503)))
        assertTrue(ErrorReports.isNetworkError(wrapped))
        assertEquals(503, ErrorReports.httpStatusOf(wrapped))
        assertFalse(ErrorReports.isNetworkError(IllegalArgumentException()))
    }

    @Test
    fun networkOverrideWins() {
        ErrorReports.handled(IllegalStateException(), "playback", network = true)
        ErrorReports.handled(IllegalStateException(), "playback", network = true)
        assertEquals(1, captured.size)
    }

    @Test
    fun dnsFailuresOnlyLeaveABreadcrumb() {
        val dns = UnknownHostException("Unable to resolve host \"anchor.fm\": No address associated with hostname")
        ErrorReports.handled(dns, "feed_refresh", "https://anchor.fm/rss")
        ErrorReports.handled(RuntimeException("wrapped", dns), "download", "https://anchor.fm/a.mp3")
        assertTrue(captured.isEmpty())
        assertEquals(2, breadcrumbs.size)
    }

    @Test
    fun timeoutsOnlyLeaveABreadcrumb() {
        ErrorReports.handled(SocketTimeoutException("timeout"), "discover_trending", "https://itunes.apple.com/x")
        assertTrue(captured.isEmpty())
        assertEquals(1, breadcrumbs.size)
    }
}
