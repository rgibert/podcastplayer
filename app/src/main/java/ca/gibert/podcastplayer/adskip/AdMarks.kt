package ca.gibert.podcastplayer.adskip

/**
 * Works out the edges of an ad the user marked with one tap somewhere inside it.
 *
 * It is a guess: ads found earlier and long pauses (quiet hashes in the episode's fingerprint)
 * are the only clues, so the user can extend, adjust or undo the result.
 */
object AdMarks {
    /** How far from the tap an edge is looked for. */
    const val REACH_MS = 60_000L

    /** Without a clue, an edge is put this far from the tap. */
    const val DEFAULT_MS = 30_000L

    /** The end is at least this far past the tap, so a tap always gets somewhere. */
    const val MIN_AHEAD_MS = 10_000L

    /** A pause closer than this before the tap is taken for one inside the ad. */
    private const val MIN_BEHIND_MS = 5_000L

    /** A tap this soon after a marked ad's end means that ad goes on. */
    const val EXTEND_WINDOW_MS = 30_000L

    /** Quiet hashes in a row that make a pause worth cutting at. */
    private const val MIN_PAUSE = 2

    /**
     * The ad around [positionMs]. [segments] are the ones the episode already has: the guess stops
     * at them, as one side of a known ad (or of audio that isn't one) is an edge of this one.
     * [hashes] is the episode's fingerprint, if it has one.
     */
    fun guess(positionMs: Long, durationMs: Long?, hashes: IntArray?, segments: List<Span>): Span {
        val before = segments.filter { it.endMs <= positionMs }.maxOfOrNull { it.endMs }
            ?.takeIf { it >= positionMs - REACH_MS }
        val start = before
            ?: hashes?.let { longestPause(it, positionMs - REACH_MS, positionMs - MIN_BEHIND_MS) }
            ?: (positionMs - DEFAULT_MS)
        return Span(start.coerceAtLeast(0), guessEnd(positionMs, durationMs, hashes, segments))
    }

    /** The end of the ad playing at [positionMs]; see [guess]. */
    fun guessEnd(positionMs: Long, durationMs: Long?, hashes: IntArray?, segments: List<Span>): Long {
        val after = segments.filter { it.startMs > positionMs }.minOfOrNull { it.startMs }
            ?.takeIf { it <= positionMs + REACH_MS }
        val end = after
            ?: hashes?.let { longestPause(it, positionMs + MIN_AHEAD_MS, positionMs + REACH_MS) }
            ?: (positionMs + DEFAULT_MS)
        return if (durationMs != null && durationMs > positionMs) end.coerceAtMost(durationMs) else end
    }

    /** The middle of the longest pause between two times, or null when nothing there is quiet. */
    private fun longestPause(hashes: IntArray, fromMs: Long, toMs: Long): Long? {
        val from = Fingerprinter.indexAt(fromMs.coerceAtLeast(0)).coerceAtMost(hashes.size)
        val to = Fingerprinter.indexAt(toMs.coerceAtLeast(0)).coerceIn(from, hashes.size)
        var best = 0
        var bestStart = 0
        var run = 0
        for (i in from until to) {
            run = if (hashes[i] == 0) run + 1 else 0
            if (run > best) {
                best = run
                bestStart = i - run + 1
            }
        }
        return if (best < MIN_PAUSE) null else Fingerprinter.timeMs(bestStart + best / 2)
    }

    /** Where [part] is in [whole], exactly, as an index into [whole]; -1 when it isn't. */
    fun indexOf(part: IntArray, whole: IntArray): Int {
        if (part.isEmpty()) return -1
        for (at in 0..whole.size - part.size) {
            var k = 0
            while (k < part.size && whole[at + k] == part[k]) k++
            if (k == part.size) return at
        }
        return -1
    }

    /**
     * The part of [match]'s other side ([RepeatMatcher.Match.bStart]) that is the same audio as
     * hashes [from] until [to] of its first side, as times; null when they don't meet.
     */
    fun otherSide(match: RepeatMatcher.Match, from: Int, to: Int): Span? {
        val start = maxOf(match.aStart, from)
        val end = minOf(match.aEnd, to)
        if (start >= end) return null
        val offset = match.bStart - match.aStart
        return Span(Fingerprinter.timeMs(start + offset), Fingerprinter.timeMs(end + offset))
    }
}
