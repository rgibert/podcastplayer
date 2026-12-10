package ca.gibert.podcastplayer.monitoring

import ca.gibert.podcastplayer.data.HttpStatusException
import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.SentryLevel
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Reports errors the app catches and handles itself (a feed that won't load, a failed
 * download) so they still reach Sentry instead of disappearing into a snackbar.
 *
 * - Sent at warning level with a `feature` tag and `handled=true`, so they're easy to
 *   filter apart from crashes.
 * - Only the host of a URL is attached, never the full URL: crash reports are promised
 *   to be anonymous and a feed URL can identify a private feed.
 * - Network errors are routine on phones. They're grouped into one issue per
 *   feature + error type, and each distinct (feature, type, host) is sent at most once per
 *   [NETWORK_THROTTLE_MS]; the rest only leave a breadcrumb. This keeps volume bounded by the
 *   number of feeds rather than by how often the phone loses signal.
 * - DNS failures and timeouts ([IgnoredErrors]) only leave a breadcrumb.
 *
 * Everything is a no-op when Sentry wasn't initialised (no DSN, or the user opted out).
 */
object ErrorReports {
    const val NETWORK_THROTTLE_MS = 6L * 60 * 60 * 1000

    private val lastSent = ConcurrentHashMap<String, Long>()

    /** Monotonic millis; replaceable in tests. */
    internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /** Replaceable in tests; defaults to Sentry. */
    internal var sink: Sink = SentrySink

    /**
     * @param feature short snake_case area, e.g. `feed_refresh`, `download`, `playback`.
     * @param url the resource involved, if any; only its host is reported.
     * @param network override for whether [e] is a network error (default: inferred from the cause chain).
     * @param httpStatus override for the HTTP status (default: from an [HttpStatusException] in the cause chain).
     * @param tags extra low-cardinality tags.
     */
    fun handled(
        e: Throwable,
        feature: String,
        url: String? = null,
        network: Boolean? = null,
        httpStatus: Int? = null,
        tags: Map<String, String> = emptyMap(),
    ) {
        if (e is CancellationException) return
        val host = hostOf(url)
        val status = httpStatus ?: httpStatusOf(e)
        val isNetwork = network ?: isNetworkError(e)
        val type = e.javaClass.simpleName.ifEmpty { e.javaClass.name }

        sink.breadcrumb(feature, "$type${status?.let { " ($it)" } ?: ""}${host?.let { " from $it" } ?: ""}")

        // Keep the breadcrumb for context, but never send errors the app can't act on.
        if (IgnoredErrors.isIgnored(e)) return

        if (isNetwork) {
            val key = listOf(feature, type, status?.toString().orEmpty(), host.orEmpty()).joinToString("|")
            val now = clock()
            var send = false
            lastSent.compute(key) { _, prev ->
                if (prev == null || now - prev >= NETWORK_THROTTLE_MS) {
                    send = true
                    now
                } else {
                    prev
                }
            }
            if (!send) return
        }

        val allTags = buildMap {
            put("handled", "true")
            put("feature", feature)
            put("error_kind", if (isNetwork) "network" else "other")
            host?.let { put("host", it) }
            status?.let { put("http_status", it.toString()) }
            putAll(tags)
        }
        val fingerprint = if (isNetwork) listOf("handled", feature, type, status?.toString() ?: "-") else null
        sink.capture(e, allTags, fingerprint)
    }

    /** Clears throttling state. For tests. */
    internal fun reset() = lastSent.clear()

    internal fun hostOf(url: String?): String? =
        url?.let { runCatching { URI(it.trim()).host }.getOrNull() }?.lowercase()?.takeIf { it.isNotEmpty() }

    internal fun httpStatusOf(e: Throwable): Int? =
        e.causes().firstNotNullOfOrNull { (it as? HttpStatusException)?.code }

    /** IOExceptions are network/IO trouble; an HTTP status error is too (the feed or file is gone). */
    internal fun isNetworkError(e: Throwable): Boolean = e.causes().any { it is IOException }

    private fun Throwable.causes(): Sequence<Throwable> =
        generateSequence(this) { t -> t.cause?.takeIf { it !== t } }.take(10)

    internal interface Sink {
        fun breadcrumb(category: String, message: String)
        fun capture(e: Throwable, tags: Map<String, String>, fingerprint: List<String>?)
    }

    internal object SentrySink : Sink {
        override fun breadcrumb(category: String, message: String) {
            Sentry.addBreadcrumb(
                Breadcrumb().apply {
                    this.category = category
                    this.message = message
                    level = SentryLevel.WARNING
                },
            )
        }

        override fun capture(e: Throwable, tags: Map<String, String>, fingerprint: List<String>?) {
            Sentry.captureException(e) { scope ->
                scope.level = SentryLevel.WARNING
                tags.forEach { (k, v) -> scope.setTag(k, v) }
                fingerprint?.let { scope.fingerprint = it }
            }
        }
    }
}
