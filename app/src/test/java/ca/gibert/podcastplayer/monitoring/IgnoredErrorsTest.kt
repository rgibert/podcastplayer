package ca.gibert.podcastplayer.monitoring

import io.sentry.SentryEvent
import io.sentry.protocol.SentryException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IgnoredErrorsTest {
    private val dns = UnknownHostException("Unable to resolve host \"anchor.fm\": No address associated with hostname")

    @Test
    fun ignoresDnsFailuresAnywhereInTheCauseChain() {
        assertTrue(IgnoredErrors.isIgnored(dns))
        assertTrue(IgnoredErrors.isIgnored(IOException("Source error", dns)))
        assertTrue(IgnoredErrors.isIgnored(IOException("Unable to resolve host \"x\": No address associated with hostname")))
    }

    @Test
    fun ignoresTimeoutsAnywhereInTheCauseChain() {
        assertTrue(IgnoredErrors.isIgnored(SocketTimeoutException("timeout")))
        assertTrue(IgnoredErrors.isIgnored(IOException("Source error", SocketTimeoutException())))
        // OkHttp's call timeout.
        assertTrue(IgnoredErrors.isIgnored(InterruptedIOException("timeout")))
    }

    @Test
    fun ignoresConnectionAbortsAnywhereInTheCauseChain() {
        val abort = SocketException("Software caused connection abort")
        assertTrue(IgnoredErrors.isIgnored(abort))
        assertTrue(IgnoredErrors.isIgnored(IOException("Source error", abort)))
    }

    @Test
    fun keepsOtherErrors() {
        assertFalse(IgnoredErrors.isIgnored(ConnectException("Connection refused")))
        assertFalse(IgnoredErrors.isIgnored(SocketException("Connection reset")))
        assertFalse(IgnoredErrors.isIgnored(InterruptedIOException("interrupted")))
        assertFalse(IgnoredErrors.isIgnored(IllegalStateException("boom")))
    }

    @Test
    fun beforeSendDropsDnsEvents() {
        assertNull(IgnoredErrors.filter(SentryEvent(RuntimeException("outer", dns))))
        assertNotNull(IgnoredErrors.filter(SentryEvent(IllegalStateException("boom"))))
    }

    @Test
    fun beforeSendDropsDnsEventsWithoutAThrowable() {
        val event = SentryEvent().apply {
            exceptions = listOf(SentryException().apply { type = "UnknownHostException"; value = dns.message })
        }
        assertNull(IgnoredErrors.filter(event))
    }

    @Test
    fun beforeSendDropsTimeoutEvents() {
        assertNull(IgnoredErrors.filter(SentryEvent(RuntimeException("outer", SocketTimeoutException("timeout")))))
        val event = SentryEvent().apply {
            exceptions = listOf(SentryException().apply { type = "SocketTimeoutException"; value = "timeout" })
        }
        assertNull(IgnoredErrors.filter(event))
    }

    @Test
    fun beforeSendDropsConnectionAbortEvents() {
        val event = SentryEvent().apply {
            exceptions = listOf(SentryException().apply { type = "SocketException"; value = "Software caused connection abort" })
        }
        assertNull(IgnoredErrors.filter(event))
    }
}
