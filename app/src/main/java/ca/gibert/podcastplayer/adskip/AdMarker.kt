package ca.gibert.podcastplayer.adskip

import ca.gibert.podcastplayer.data.db.EpisodeSegmentEntity
import ca.gibert.podcastplayer.monitoring.ErrorReports
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The player's "This is an ad" button: marks the ad at the play head and jumps to its end, then
 * offers to undo or adjust that for as long as [AdSkipRepository] waits to learn its audio.
 * Runs on the main thread.
 */
class AdMarker(
    private val scope: CoroutineScope,
    private val repository: AdSkipRepository,
    private val skipper: AdSkipper,
) {
    private val _last = MutableStateFlow<AdSkipRepository.Marked?>(null)

    /** The latest mark, while it can be undone. */
    val last: StateFlow<AdSkipRepository.Marked?> = _last.asStateFlow()

    private var clearJob: Job? = null
    private var marking = false

    fun mark(episodeId: Long, positionMs: Long, durationMs: Long?) {
        if (marking) return
        marking = true
        // The new segment can reach the skipper before it is known here which one it is.
        skipper.holdAutoSkip(true)
        scope.launch {
            try {
                val marked = repository.markAd(episodeId, positionMs, durationMs) ?: return@launch
                skipper.skipMarked(marked.segment)
                show(marked)
            } catch (e: Exception) {
                ErrorReports.handled(e, "ad_mark")
            } finally {
                skipper.holdAutoSkip(false)
                marking = false
            }
        }
    }

    /** Takes the last mark back and returns to where the button was tapped. */
    fun undo() {
        val marked = _last.value ?: return
        _last.value = null
        launch {
            skipper.returnTo(marked.segment.episodeId, marked.tappedMs)
            repository.undoMark(marked)
        }
    }

    /** Saves new edges for a mark. If it is the one just skipped, playback moves to its new end. */
    fun adjust(segment: EpisodeSegmentEntity, startMs: Long, endMs: Long) {
        val updated = segment.copy(startMs = startMs, endMs = endMs)
        val isLast = _last.value?.segment?.id == segment.id
        if (isLast) {
            _last.value = null
            if (endMs != segment.endMs) skipper.skipMarked(updated)
        }
        launch { repository.adjustMark(segment.id, startMs, endMs) }
    }

    fun remove(segment: EpisodeSegmentEntity) {
        if (_last.value?.segment?.id == segment.id) _last.value = null
        launch { repository.reject(segment.id) }
    }

    private fun show(marked: AdSkipRepository.Marked) {
        _last.value = marked
        clearJob?.cancel()
        clearJob = scope.launch {
            delay(AdSkipRepository.LEARN_DELAY_MS)
            if (_last.value == marked) _last.value = null
        }
    }

    private fun launch(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                ErrorReports.handled(e, "ad_mark")
            }
        }
    }
}
