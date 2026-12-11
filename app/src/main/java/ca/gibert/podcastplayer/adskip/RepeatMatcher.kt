package ca.gibert.podcastplayer.adskip

/**
 * Finds stretches of audio two episodes share, from their [Fingerprinter] hashes.
 *
 * 1. Every hash of [b] is indexed by its upper and lower 16 bits. Each half of each hash of [a]
 *    that is found votes for the time offset between the two positions. Halves are used because
 *    re-encoding flips a few bits, so whole 32-bit hashes rarely match exactly.
 * 2. The offsets with the most votes are checked frame by frame: wherever a sliding window of
 *    hashes differs in at most [MAX_BIT_ERROR_RATE] of its bits, the audio is the same.
 * 3. Runs of matching frames between [minFrames] and [maxFrames] long are returned.
 */
object RepeatMatcher {
    /** Matching frames in both episodes, as hash indexes; ends exclusive. */
    data class Match(val aStart: Int, val aEnd: Int, val bStart: Int, val bEnd: Int) {
        val length: Int get() = aEnd - aStart
    }

    const val WINDOW = 32 // ~2 s
    const val MAX_BIT_ERROR_RATE = 0.30
    private const val MAX_GAP = 16 // ~1 s of disagreement inside a match is bridged
    private const val MIN_VOTES = 10
    private const val MAX_CANDIDATES = 40
    internal const val MAX_BUCKET = 64 // very common half-hashes carry no information

    fun find(a: IntArray, b: IntArray, minFrames: Int, maxFrames: Int): List<Match> =
        find(a, Index(b), minFrames, maxFrames)

    /** Like [find], against a prebuilt [Index], so one episode can be searched for many ads. */
    fun find(a: IntArray, index: Index, minFrames: Int, maxFrames: Int): List<Match> {
        val b = index.hashes
        if (a.size < minFrames || b.size < minFrames) return emptyList()
        val votes = IntArray(a.size + b.size)
        // Offsets are collected as they reach the threshold, so the vote array is never scanned.
        val reached = mutableListOf<Int>()
        fun vote(k: Int) {
            if (++votes[k] == MIN_VOTES) reached += k
        }
        for (i in a.indices) {
            val h = a[i]
            if (h == 0) continue
            index.forEach(h ushr 16, upper = true) { j -> vote(j - i + a.size) }
            index.forEach(h and 0xFFFF, upper = false) { j -> vote(j - i + a.size) }
        }

        val candidates = reached.sortedByDescending { votes[it] }.take(MAX_CANDIDATES)

        val matches = mutableListOf<Match>()
        for (c in candidates) {
            val offset = c - a.size // j = i + offset
            for (m in verify(a, b, offset, minFrames, maxFrames)) {
                // Neighbouring offsets find the same audio; keep the longest of those finds.
                val clash = matches.indexOfFirst { sameFind(it, m) }
                when {
                    clash < 0 -> matches += m
                    matches[clash].length < m.length -> matches[clash] = m
                }
            }
        }
        return splitNeighbours(matches.sortedBy { it.aStart })
    }

    /**
     * Whether two finds are the same stretch of audio at nearly the same alignment: most of each
     * side overlaps. Back-to-back ads only touch at their edges, and the same ad heard twice in
     * [b] overlaps in [a] only, so both stay separate finds.
     */
    internal fun sameFind(x: Match, y: Match): Boolean {
        val shorter = minOf(x.length, y.length)
        val aOverlap = minOf(x.aEnd, y.aEnd) - maxOf(x.aStart, y.aStart)
        val bOverlap = minOf(x.bEnd, y.bEnd) - maxOf(x.bStart, y.bStart)
        return aOverlap * 2 >= shorter && bOverlap * 2 >= shorter
    }

    /**
     * The sliding window lets each find run up to half a window past its audio, so back-to-back
     * ads overlap a little in [a]. Such neighbours (sorted by [Match.aStart]) are cut apart in the
     * middle of their overlap, which is about where one ad ends and the next begins.
     */
    private fun splitNeighbours(sorted: List<Match>): List<Match> {
        val out = sorted.toMutableList()
        for (k in 1 until out.size) {
            val prev = out[k - 1]
            val next = out[k]
            val overlap = prev.aEnd - next.aStart
            if (overlap <= 0 || overlap * 2 >= minOf(prev.length, next.length)) continue
            val cut = next.aStart + overlap / 2
            out[k - 1] = prev.copy(aEnd = cut, bEnd = prev.bEnd - (prev.aEnd - cut))
            out[k] = next.copy(aStart = cut, bStart = next.bStart + (cut - next.aStart))
        }
        return out
    }

    /** Matching runs when b[i + offset] is aligned with a[i]. */
    internal fun verify(a: IntArray, b: IntArray, offset: Int, minFrames: Int, maxFrames: Int): List<Match> {
        val from = maxOf(0, -offset)
        val to = minOf(a.size, b.size - offset)
        if (to - from < minFrames) return emptyList()
        val n = to - from
        // Bit errors per aligned frame, or -1 when either side is quiet.
        val errors = IntArray(n) { k ->
            val x = a[from + k]
            val y = b[from + k + offset]
            if (x == 0 || y == 0) -1 else Integer.bitCount(x xor y)
        }
        val good = BooleanArray(n)
        var sum = 0
        var valid = 0
        val half = WINDOW / 2
        // Window [k - half, k + half) around each frame, slid incrementally.
        fun add(k: Int, sign: Int) {
            if (k < 0 || k >= n || errors[k] < 0) return
            sum += sign * errors[k]
            valid += sign
        }
        for (k in -half until half) add(k, 1)
        for (k in 0 until n) {
            good[k] = valid * 2 >= WINDOW && sum <= MAX_BIT_ERROR_RATE * 32 * valid
            add(k - half, -1)
            add(k + half, 1)
        }

        val out = mutableListOf<Match>()
        var k = 0
        while (k < n) {
            if (!good[k]) {
                k++
                continue
            }
            val start = k
            var end = k + 1
            var gap = 0
            var j = end
            while (j < n && gap <= MAX_GAP) {
                if (good[j]) {
                    end = j + 1
                    gap = 0
                } else {
                    gap++
                }
                j++
            }
            val len = end - start
            if (len in minFrames..maxFrames) {
                out += Match(from + start, from + end, from + start + offset, from + end + offset)
            }
            k = end
        }
        return out
    }

    /** Compact index of hash halves to positions (counting sort into one array per half). */
    class Index(val hashes: IntArray) {
        private val upperStart = IntArray(65_537)
        private val lowerStart = IntArray(65_537)
        private val upperPos: IntArray
        private val lowerPos: IntArray

        init {
            for (h in hashes) {
                if (h == 0) continue
                upperStart[(h ushr 16) + 1]++
                lowerStart[(h and 0xFFFF) + 1]++
            }
            for (i in 1 until 65_537) {
                upperStart[i] += upperStart[i - 1]
                lowerStart[i] += lowerStart[i - 1]
            }
            upperPos = IntArray(upperStart[65_536])
            lowerPos = IntArray(lowerStart[65_536])
            val uFill = upperStart.copyOf()
            val lFill = lowerStart.copyOf()
            for ((j, h) in hashes.withIndex()) {
                if (h == 0) continue
                upperPos[uFill[h ushr 16]++] = j
                lowerPos[lFill[h and 0xFFFF]++] = j
            }
        }

        internal inline fun forEach(key: Int, upper: Boolean, action: (Int) -> Unit) {
            val starts = if (upper) upperStart else lowerStart
            val positions = if (upper) upperPos else lowerPos
            val s = starts[key]
            val e = starts[key + 1]
            if (e - s > MAX_BUCKET) return
            for (p in s until e) action(positions[p])
        }
    }
}
