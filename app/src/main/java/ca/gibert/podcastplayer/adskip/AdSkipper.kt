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
    /** Notes skip decisions (Sentry breadcrumbs), to diagnose ads that weren't skipped. */
    private val log: (String) -> Unit = {},
) {

    /** The ad under the play head, while it plays (button mode, or after an undo). */
    data class Active(val episodeId: Long, val segment: EpisodeSegmentEntity)

    /**
     * An automatic skip, offered for undo: from the start of [segment] to [toMs], past any ads
     * right after it.
     */
    data class Skipped(val episodeId: Long, val segment: EpisodeSegmentEntity, val toMs: Long = segment.endMs) {
        val lengthMs: Long get() = toMs - segment.startMs
    }

    private var episodeId: Long? = null
    private var segments: List<EpisodeSegmentEntity> = emptyList()
    private var mode = AdSkipMode.OFF
    private var held = false
    private val skippedOnce = mutableSetOf<Long>()
    private var seek: ((Long) -> Unit)? = null
    private var clearJob: Job? = null

    /**
     * Where playback last started playing straight on from: the episode's first position, or
     * where a seek landed. Null until the first position after a change of episode.
     */
    private var playedFrom: Long? = null

    /** True while [playedFrom] is where the episode started (no seek since). */
    private var playedFromStart = false

    /**
     * Where the last seek started from, when it was a short jump forward (a skip-forward tap):
     * an ad it lands in the middle of was skipped into, not chosen, so it is still skipped.
     */
    private var jumpedFrom: Long? = null

    /** Ads already logged as played without an automatic skip, to log each once. */
    private val loggedNotSkipped = mutableSetOf<Long>()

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

    /**
     * An episode was loaded into the player, possibly the same one again (played once more
     * after it ended): it starts afresh, so its ads are skipped again. Its segments come with
     * the next [bind]; until then nothing is skipped rather than using the previous episode's.
     */
    fun load(episodeId: Long?) {
        if (episodeId != this.episodeId) {
            segments = emptyList()
            mode = AdSkipMode.OFF
        }
        this.episodeId = episodeId
        reset()
    }

    private fun reset() {
        skippedOnce.clear()
        loggedNotSkipped.clear()
        _lastSkip.value = null
        _active.value = null
        playedFrom = null
        playedFromStart = false
        jumpedFrom = null
    }

    /** The loaded episode, its segments and its podcast's mode. */
    fun bind(episodeId: Long?, segments: List<EpisodeSegmentEntity>, mode: AdSkipMode) {
        if (episodeId != this.episodeId) reset()
        this.episodeId = episodeId
        val m = if (mode == AdSkipMode.DEFAULT) AdSkipMode.OFF else mode // callers pass a resolved mode
        this.segments = if (m == AdSkipMode.OFF) emptyList() else segments.filter { !it.rejected }
        this.mode = m
        val a = _active.value
        if (a != null && (a.episodeId != episodeId || this.segments.none { it.id == a.segment.id })) {
            _active.value = null
        }
    }

    /** A seek (by the user or by a skip) from [fromMs] landed at [positionMs]. */
    fun onSeek(positionMs: Long, fromMs: Long? = null) {
        playedFrom = positionMs
        playedFromStart = false
        jumpedFrom = fromMs?.takeIf { positionMs > it && positionMs - it <= FORWARD_JUMP_MS }
    }

    /** Called often while playing. Returns true when it jumped over an ad. */
    fun onPosition(positionMs: Long): Boolean {
        val id = episodeId
        if (playedFrom == null) {
            playedFrom = positionMs
            playedFromStart = true
        }
        // Only skip an ad that starts playing, not one the user scrubbed into the middle of,
        // and only once, so after Undo (or seeking back) it plays. Ads can overlap (one found
        // by its audio, another by a chapter), so any of those under the play head may qualify.
        val skippable = if (mode == AdSkipMode.AUTO && !held) {
            segmentsAt(positionMs).firstOrNull { it.id !in skippedOnce && playedInto(it, positionMs) }
        } else {
            null
        }
        val seg = skippable ?: segmentAt(positionMs)
        if (id == null || seg == null) {
            _active.value = null
            return false
        }
        if (skippable != null) {
            val target = seek ?: return false
            // The whole break goes in one jump: the ads right after this one are skipped too,
            // rather than landing in (or past the start of) the next and playing it.
            val (end, chained) = breakFrom(seg) { it.id !in skippedOnce }
            skippedOnce += chained
            _active.value = null
            target(end)
            log("Ad skipped: ${seg.source} ${seg.startMs}-${seg.endMs} ms at $positionMs ms, to $end ms")
            val event = Skipped(id, seg, end)
            _lastSkip.value = event
            _skips.tryEmit(event)
            clearJob?.cancel()
            clearJob = scope.launch {
                delay(UNDO_WINDOW_MS)
                if (_lastSkip.value == event) _lastSkip.value = null
            }
            return true
        }
        if (mode == AdSkipMode.AUTO && !held && loggedNotSkipped.add(seg.id)) {
            val why = if (seg.id in skippedOnce) "already skipped or undone" else "entered by a seek"
            log(
                "Ad not skipped ($why): ${seg.source} ${seg.startMs}-${seg.endMs} ms at $positionMs ms, " +
                    "playing from ${playedFrom} ms" + (jumpedFrom?.let { ", jumped from $it ms" } ?: "") +
                    if (playedFromStart) " (episode start)" else "",
            )
        }
        val a = Active(id, seg)
        if (_active.value != a) _active.value = a
        return false
    }

    /** End of the ad at [positionMs], so skip-forward can jump past it. */
    fun segmentEndAt(positionMs: Long): Long? = segmentAt(positionMs)?.let { breakFrom(it).first }

    fun skipActive() {
        val a = _active.value ?: return
        if (a.episodeId != episodeId) return
        val (end, chained) = breakFrom(a.segment)
        skippedOnce += chained
        _active.value = null
        seek?.invoke(end)
    }

    /** While on, ads play instead of being skipped: one is being marked, or its edges adjusted. */
    fun holdAutoSkip(on: Boolean) {
        held = on
    }

    /** Jumps to the end of the break that [segment], an ad the user just marked, is in. */
    fun skipMarked(segment: EpisodeSegmentEntity) {
        if (segment.episodeId != episodeId) return
        val (end, chained) = breakFrom(segment)
        skippedOnce += chained
        _active.value = null
        seek?.invoke(end)
    }

    /** Goes back to [positionMs], if [episodeId] is still the one playing. */
    fun returnTo(episodeId: Long, positionMs: Long) {
        if (episodeId == this.episodeId) seek?.invoke(positionMs)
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

    /**
     * True when playback reached [seg] by playing rather than by a seek into its middle: it is
     * just starting, playback has run on from before its start (its segment can arrive late,
     * e.g. chapters fetched once the episode plays), or it opens the episode and playback
     * started inside it (the intro skip, or a resume, landing in a pre-roll), or a skip-forward
     * tap from before it landed in its middle (e.g. skipping through an ad that wasn't detected
     * into the next one).
     */
    private fun playedInto(seg: EpisodeSegmentEntity, positionMs: Long): Boolean {
        if (positionMs - seg.startMs < ENTER_WINDOW_MS) return true
        val from = playedFrom ?: return false
        if (from <= seg.startMs + ENTER_WINDOW_MS) return true
        jumpedFrom?.let { if (it < seg.startMs) return true }
        return playedFromStart && seg.startMs <= ENTER_WINDOW_MS
    }

    private fun segmentsAt(positionMs: Long): List<EpisodeSegmentEntity> =
        segments.filter { positionMs >= it.startMs && positionMs < it.endMs - END_SLACK_MS }

    private fun segmentAt(positionMs: Long): EpisodeSegmentEntity? = segmentsAt(positionMs).firstOrNull()

    /**
     * Where the ad break that [first] starts ends: past every ad that overlaps it or starts within
     * [CHAIN_GAP_MS] of its end, and of those ads in turn, among the ones [include] accepts.
     * Returns that end and the ids of the ads it covers, [first] included.
     */
    private fun breakFrom(
        first: EpisodeSegmentEntity,
        include: (EpisodeSegmentEntity) -> Boolean = { true },
    ): Pair<Long, Set<Long>> {
        var end = first.endMs
        val ids = mutableSetOf(first.id)
        // Sorted by start, so one pass follows the chain however long it is.
        for (s in segments.sortedBy { it.startMs }) {
            if (s.id in ids || s.startMs > end + CHAIN_GAP_MS || s.endMs <= end || !include(s)) continue
            end = s.endMs
            ids += s.id
        }
        return end to ids
    }

    companion object {
        /** How far into an ad playback may be for it still to be skipped automatically. */
        const val ENTER_WINDOW_MS = 3_000L

        /** The last second of an ad isn't worth skipping. */
        const val END_SLACK_MS = 1_000L
        const val UNDO_WINDOW_MS = 8_000L

        /** Ads this close together are one break, skipped in one jump. */
        const val CHAIN_GAP_MS = 3_000L

        /**
         * A forward seek at most this long is a skip-forward tap (the longest setting is 90 s),
         * not a scrub to a chosen spot.
         */
        const val FORWARD_JUMP_MS = 90_000L
    }
}
