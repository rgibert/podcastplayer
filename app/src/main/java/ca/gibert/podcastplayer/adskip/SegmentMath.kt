package ca.gibert.podcastplayer.adskip

/** A detected segment; [rejected] ones were marked "Not an ad" and are never skipped. */
data class Span(val startMs: Long, val endMs: Long, val rejected: Boolean = false) {
    val lengthMs: Long get() = endMs - startMs
}

object SegmentMath {
    /** Ranges closer than this are joined: back-to-back ads become one break. */
    const val JOIN_GAP_MS = 2_000L

    /** See [withoutMarked]. */
    private const val MARK_SLIVER_MS = 3_000L

    fun overlapMs(a: Span, b: Span): Long =
        (minOf(a.endMs, b.endMs) - maxOf(a.startMs, b.startMs)).coerceAtLeast(0)

    /** Unions overlapping spans and those within [gapMs] of each other. Flags are ignored. */
    fun union(spans: List<Span>, gapMs: Long = JOIN_GAP_MS, rejected: Boolean = false): List<Span> {
        val sorted = spans.filter { it.endMs > it.startMs }.sortedBy { it.startMs }
        val out = mutableListOf<Span>()
        for (s in sorted) {
            val last = out.lastOrNull()
            if (last != null && s.startMs <= last.endMs + gapMs) {
                out[out.lastIndex] = last.copy(endMs = maxOf(last.endMs, s.endMs))
            } else {
                out += Span(s.startMs, s.endMs, rejected)
            }
        }
        return out
    }

    /**
     * Merges spans that are mostly (half or more of the shorter) the same audio, e.g. one ad found
     * by several episodes with slightly different edges. Spans that only touch or overlap a little,
     * like back-to-back ads, stay separate. Flags are ignored.
     */
    fun mergeSame(spans: List<Span>): List<Span> {
        val sorted = spans.filter { it.endMs > it.startMs }.sortedBy { it.startMs }
        val out = mutableListOf<Span>()
        for (s in sorted) {
            val last = out.lastOrNull()
            if (last != null && overlapMs(last, s) * 2 >= minOf(last.lengthMs, s.lengthMs)) {
                out[out.lastIndex] = Span(last.startMs, maxOf(last.endMs, s.endMs))
            } else {
                out += Span(s.startMs, s.endMs)
            }
        }
        return out
    }

    /** The parts of [span] that none of [cut] covers, in order. */
    fun subtract(span: Span, cut: List<Span>): List<Span> {
        var pieces = listOf(span)
        for (c in cut) {
            pieces = pieces.flatMap { p ->
                if (overlapMs(p, c) == 0L) {
                    listOf(p)
                } else {
                    listOfNotNull(
                        p.copy(endMs = c.startMs).takeIf { it.lengthMs > 0 },
                        p.copy(startMs = c.endMs).takeIf { it.lengthMs > 0 },
                    )
                }
            }
        }
        return pieces
    }

    /**
     * Adds [incoming] spans to an episode's [existing] ones.
     * - An incoming span that mostly (half or more) covers a rejected span's audio stays rejected:
     *   the user already said that audio isn't an ad.
     * - Rejected and accepted spans are unioned separately, so a rejected intro never
     *   swallows the ad right after it; accepted spans mostly inside a rejected one are dropped.
     */
    fun combine(existing: List<Span>, incoming: List<Span>, gapMs: Long = JOIN_GAP_MS): List<Span> {
        val rejectedBefore = existing.filter { it.rejected }
        val marked = incoming.map { s ->
            if (s.rejected || rejectedBefore.any { overlapMs(it, s) * 2 >= s.lengthMs }) s.copy(rejected = true) else s
        }
        val all = existing + marked
        val rejected = union(all.filter { it.rejected }, gapMs = 0, rejected = true)
        val accepted = union(all.filter { !it.rejected }, gapMs)
            .filter { a -> rejected.none { overlapMs(it, a) * 2 >= a.lengthMs } }
        return (rejected + accepted).sortedBy { it.startMs }
    }

    /**
     * [incoming] without what [marks], ads marked by hand, already cover. Slivers left at a mark's
     * edges are dropped: the two finds are the same ad. Rejected spans are kept whole.
     */
    fun withoutMarked(incoming: List<Span>, marks: List<Span>): List<Span> = incoming.flatMap { s ->
        if (s.rejected || marks.none { overlapMs(it, s) > 0 }) {
            listOf(s)
        } else {
            subtract(s, marks).filter { it.lengthMs >= MARK_SLIVER_MS }
        }
    }

    /**
     * The [candidates] (shorter repeats) that are part of an ad break: within [gapMs] of one of
     * the [ads], or of a candidate already kept, so a run of short ads next to a long one is kept
     * whole. Kept in the order given.
     */
    fun nextToAds(candidates: List<Span>, ads: List<Span>, gapMs: Long = JOIN_GAP_MS): List<Span> {
        fun near(x: Span, y: Span) = x.startMs <= y.endMs + gapMs && y.startMs <= x.endMs + gapMs
        val anchors = ads.filter { !it.rejected }.toMutableList()
        val left = candidates.toMutableList()
        val kept = mutableSetOf<Span>()
        while (true) {
            val next = left.filter { c -> anchors.any { near(it, c) } }
            if (next.isEmpty()) break
            left -= next.toSet()
            anchors += next
            kept += next
        }
        return candidates.filter { it in kept }
    }

    /**
     * Splits a catalog entry [length] long (in hashes) by the parts of it [cover] covers: the
     * covered parts and the rest, each without pieces shorter than [minLength]. With nothing left
     * over, the whole entry is covered.
     */
    fun splitByCover(length: Long, cover: List<Span>, minLength: Long): Pair<List<Span>, List<Span>> {
        val inside = union(cover.map { Span(it.startMs.coerceIn(0, length), it.endMs.coerceIn(0, length)) }, gapMs = 0)
        val outside = subtract(Span(0, length), inside).filter { it.lengthMs >= minLength }
        if (outside.isEmpty()) return listOf(Span(0, length)) to emptyList()
        return inside.filter { it.lengthMs >= minLength } to outside
    }

    /** Whether [range] (e.g. matched audio in another episode) mostly covers a rejected span. */
    fun coversRejected(spans: List<Span>, range: Span): Boolean =
        spans.any { it.rejected && overlapMs(it, range) * 2 >= minOf(it.lengthMs, range.lengthMs) }
}
