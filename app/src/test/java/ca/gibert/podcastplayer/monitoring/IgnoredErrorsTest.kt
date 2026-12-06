package ca.gibert.podcastplayer.monitoring

import io.sentry.SentryEvent
import io.sentry.protocol.SentryException
import java.io.IOException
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
    fun keepsOtherErrors() {
        assertFalse(IgnoredErrors.isIgnored(SocketTimeoutException()))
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
}
