package ca.gibert.podcastplayer.monitoring

import io.sentry.SentryEvent
import java.net.UnknownHostException

/**
 * Errors that are never worth a Sentry event because the app can't do anything about them.
 *
 * - DNS failures (`Unable to resolve host "x": No address associated with hostname`): the
 *   phone is offline, on a captive portal, or the feed's domain is gone. They still leave a
 *   breadcrumb and the user still sees an error; they just don't become Sentry issues.
 *
 * Applied globally through `beforeSend`, so it covers every capture path (ErrorReports,
 * direct `Sentry.captureException` calls, and the SDK's own integrations).
 */
object IgnoredErrors {
    private const val DNS_MESSAGE = "Unable to resolve host"

    fun isIgnored(e: Throwable): Boolean =
        generateSequence(e) { t -> t.cause?.takeIf { it !== t } }.take(10).any(::isDnsFailure)

    /** For `SentryOptions.beforeSend`: returns null to drop the event. */
    fun filter(event: SentryEvent): SentryEvent? {
        event.throwable?.let { if (isIgnored(it)) return null }
        val dnsInExceptions = event.exceptions.orEmpty().any {
            it.type == "UnknownHostException" || it.value?.startsWith(DNS_MESSAGE) == true
        }
        return if (dnsInExceptions) null else event
    }

    private fun isDnsFailure(t: Throwable): Boolean =
        t is UnknownHostException || t.message?.startsWith(DNS_MESSAGE) == true
}
