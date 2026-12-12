package ca.gibert.podcastplayer.monitoring

import io.sentry.SentryEvent
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Errors that are never worth a Sentry event because the app can't do anything about them.
 *
 * - DNS failures (`Unable to resolve host "x": No address associated with hostname`): the
 *   phone is offline, on a captive portal, or the feed's domain is gone. They still leave a
 *   breadcrumb and the user still sees an error; they just don't become Sentry issues.
 * - Timeouts (`SocketTimeoutException`, or OkHttp's `InterruptedIOException("timeout")` when a
 *   call's overall deadline passes): a slow server or a weak signal. Same treatment as DNS.
 * - Connection aborts (`SocketException: Software caused connection abort`, ECONNABORTED): the
 *   phone dropped the network mid-transfer (Wi-Fi to cellular, doze, airplane mode).
 *
 * Applied globally through `beforeSend`, so it covers every capture path (ErrorReports,
 * direct `Sentry.captureException` calls, and the SDK's own integrations).
 */
object IgnoredErrors {
    private const val DNS_MESSAGE = "Unable to resolve host"
    private const val TIMEOUT_MESSAGE = "timeout"
    private const val ABORT_MESSAGE = "Software caused connection abort"

    fun isIgnored(e: Throwable): Boolean =
        generateSequence(e) { t -> t.cause?.takeIf { it !== t } }.take(10).any { isDnsFailure(it) || isTimeout(it) || isConnectionAbort(it) }

    /** For `SentryOptions.beforeSend`: returns null to drop the event. */
    fun filter(event: SentryEvent): SentryEvent? {
        event.throwable?.let { if (isIgnored(it)) return null }
        val ignoredInExceptions = event.exceptions.orEmpty().any {
            it.type == "UnknownHostException" || it.value?.startsWith(DNS_MESSAGE) == true ||
                it.type == "SocketTimeoutException" ||
                (it.type == "InterruptedIOException" && it.value == TIMEOUT_MESSAGE) ||
                (it.type == "SocketException" && it.value?.startsWith(ABORT_MESSAGE) == true)
        }
        return if (ignoredInExceptions) null else event
    }

    private fun isDnsFailure(t: Throwable): Boolean =
        t is UnknownHostException || t.message?.startsWith(DNS_MESSAGE) == true

    private fun isTimeout(t: Throwable): Boolean =
        t is SocketTimeoutException || (t is InterruptedIOException && t.message == TIMEOUT_MESSAGE)

    private fun isConnectionAbort(t: Throwable): Boolean =
        t is SocketException && t.message?.startsWith(ABORT_MESSAGE) == true
}
