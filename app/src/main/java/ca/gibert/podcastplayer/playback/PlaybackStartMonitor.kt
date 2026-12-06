package ca.gibert.podcastplayer.playback

import io.sentry.ITransaction
import io.sentry.Sentry
import io.sentry.SpanStatus
import io.sentry.TransactionOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Sent to Sentry (never thrown) when the player was asked to play but never started. */
class PlaybackStallException(message: String) : Exception(message)

/**
 * Watches one attempt to start playing:
 * - times it as a Sentry performance transaction (`playback.start`, or `playback.handoff`
 *   when a stream is swapped for its finished download), tagged with the source and host,
 * - catches the silent failure where the player buffers forever without raising an error:
 *   after [timeoutMs] it calls [onStall] so the user gets a message and Sentry gets a report.
 *
 * Main-thread only. All Sentry calls are no-ops when Sentry is off.
 */
class PlaybackStartMonitor(
    private val scope: CoroutineScope,
    private val timeoutMs: Long = STALL_TIMEOUT_MS,
    private val onStall: (source: String, host: String?) -> Unit,
) {
    private var transaction: ITransaction? = null
    private var watchdog: Job? = null

    /** True between [begin] and the attempt finishing. */
    val isActive: Boolean get() = watchdog != null

    fun begin(name: String, source: String, host: String?) {
        finish(SpanStatus.CANCELLED)
        transaction = Sentry.startTransaction(
            name,
            name,
            TransactionOptions().apply { isBindToScope = false },
        ).apply {
            setTag("source", source)
            host?.let { setTag("host", it) }
        }
        watchdog = scope.launch {
            delay(timeoutMs)
            watchdog = null
            onStall(source, host)
            transaction?.finish(SpanStatus.DEADLINE_EXCEEDED)
            transaction = null
        }
    }

    /** Audio is playing. */
    fun started() = finish(SpanStatus.OK)

    /** The player reported an error (reported separately). */
    fun failed() = finish(SpanStatus.INTERNAL_ERROR)

    /** Paused, switched away or shut down before starting. */
    fun cancel() = finish(SpanStatus.CANCELLED)

    private fun finish(status: SpanStatus) {
        watchdog?.cancel()
        watchdog = null
        transaction?.finish(status)
        transaction = null
    }

    companion object {
        const val STALL_TIMEOUT_MS = 20_000L
        const val START = "playback.start"
        const val HANDOFF = "playback.handoff"
    }
}
