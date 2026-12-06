package ca.gibert.podcastplayer.adskip

import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.EpisodeSegmentEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Skips ads in the playing episode. The playback service feeds it the episode's segments and
 * the play position; the player UI reads [active] and [lastSkip] and calls [skipActive],
 * [undo] and [reject]. Everything runs on the main thread.
 */
class AdSkipper(
    private val scope: CoroutineScope,
    /** Persists a "Not an ad" ([AdSkipRepository.reject]). */
    private val rejectSegment: suspend (Long) -> Unit,
) {

    /** The ad under the play head, while it plays (button mode, or after an undo). */
    data class Active(val episodeId: Long, val segment: EpisodeSegmentEntity)

    /** An automatic skip, offered for undo. */
    data class Skipped(val episodeId: Long, val segment: EpisodeSegmentEntity)

    private var episodeId: Long? = null
    private var segments: List<EpisodeSegmentEntity> = emptyList()
    private var mode = AdSkipMode.OFF
    private val skippedOnce = mutableSetOf<Long>()
    private var seek: ((Long) -> Unit)? = null
    private var clearJob: Job? = null

    private val _active = MutableStateFlow<Active?>(null)
    val active: StateFlow<Active?> = _active.asStateFlow()

    private val _lastSkip = MutableStateFlow<Skipped?>(null)

    /** The latest automatic skip, for a few seconds after it happened. */
    val lastSkip: StateFlow<Skipped?> = _lastSkip.asStateFlow()

    private val _skips = MutableSharedFlow<Skipped>(extraBufferCapacity = 4)

    /** Every automatic skip, for a snackbar. */
    val skips: SharedFlow<Skipped> = _skips.asSharedFlow()

    fun attach(seek: (Long) -> Unit) {
        this.seek = seek
    }

    fun detach() {
        seek = null
        bind(null, emptyList(), AdSkipMode.OFF)
    }

    /** The loaded episode, its segments and its podcast's mode. */
    fun bind(episodeId: Long?, segments: List<EpisodeSegmentEntity>, mode: AdSkipMode) {
        if (episodeId != this.episodeId) {
            skippedOnce.clear()
            _lastSkip.value = null
        }
        this.episodeId = episodeId
        val m = if (mode == AdSkipMode.DEFAULT) AdSkipMode.OFF else mode // callers pass a resolved mode
        this.segments = if (m == AdSkipMode.OFF) emptyList() else segments.filter { !it.rejected }
        this.mode = m
        val a = _active.value
        if (a != null && (a.episodeId != episodeId || this.segments.none { it.id == a.segment.id })) {
            _active.value = null
        }
    }

    /** Called often while playing. Returns true when it jumped over an ad. */
    fun onPosition(positionMs: Long): Boolean {
        val id = episodeId
        val seg = segmentAt(positionMs)
        if (id == null || seg == null) {
            _active.value = null
            return false
        }
        // Only skip an ad that starts playing, not one the user scrubbed into the middle of,
        // and only once, so after Undo (or seeking back) it plays.
        if (mode == AdSkipMode.AUTO && seg.id !in skippedOnce && positionMs - seg.startMs < ENTER_WINDOW_MS) {
            val target = seek ?: return false
            skippedOnce += seg.id
            _active.value = null
            target(seg.endMs)
            val event = Skipped(id, seg)
            _lastSkip.value = event
            _skips.tryEmit(event)
            clearJob?.cancel()
            clearJob = scope.launch {
                delay(UNDO_WINDOW_MS)
                if (_lastSkip.value == event) _lastSkip.value = null
            }
            return true
        }
        val a = Active(id, seg)
        if (_active.value != a) _active.value = a
        return false
    }

    /** End of the ad at [positionMs], so skip-forward can jump past it. */
    fun segmentEndAt(positionMs: Long): Long? = segmentAt(positionMs)?.endMs

    fun skipActive() {
        val a = _active.value ?: return
        if (a.episodeId != episodeId) return
        skippedOnce += a.segment.id
        _active.value = null
        seek?.invoke(a.segment.endMs)
    }

    /** Goes back to the start of an automatically skipped ad and lets it play. */
    fun undo(event: Skipped) {
        if (event.episodeId != episodeId) return
        skippedOnce += event.segment.id
        _lastSkip.value = null
        seek?.invoke(event.segment.startMs)
    }

    /** "Not an ad": stops skipping it now and in other episodes with the same audio. */
    fun reject(segment: EpisodeSegmentEntity) {
        segments = segments.filter { it.id != segment.id }
        if (_active.value?.segment?.id == segment.id) _active.value = null
        if (_lastSkip.value?.segment?.id == segment.id) _lastSkip.value = null
        scope.launch { rejectSegment(segment.id) }
    }

    private fun segmentAt(positionMs: Long): EpisodeSegmentEntity? =
        segments.firstOrNull { positionMs >= it.startMs && positionMs < it.endMs - END_SLACK_MS }

    companion object {
        /** How far into an ad playback may be for it still to be skipped automatically. */
        const val ENTER_WINDOW_MS = 3_000L

        /** The last second of an ad isn't worth skipping. */
        const val END_SLACK_MS = 1_000L
        const val UNDO_WINDOW_MS = 8_000L
    }
}
