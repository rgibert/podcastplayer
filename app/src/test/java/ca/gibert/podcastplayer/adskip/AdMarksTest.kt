package ca.gibert.podcastplayer.adskip

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdMarksTest {
    private val minute = 60_000L

    /** Ten minutes of audio with pauses at the given times, each with its length in hashes. */
    private fun audio(vararg pauses: Pair<Long, Int>): IntArray {
        val random = Random(1)
        val hashes = IntArray(Fingerprinter.indexAt(10 * minute)) { random.nextInt() or 1 }
        for ((at, length) in pauses) hashes.fill(0, Fingerprinter.indexAt(at), Fingerprinter.indexAt(at) + length)
        return hashes
    }

    private fun assertNear(expected: Long, actual: Long) =
        assertTrue(abs(expected - actual) <= 1_000, "expected about $expected, was $actual")

    @Test
    fun `without clues the edges are a fixed distance from the tap`() {
        assertEquals(Span(270_000, 330_000), AdMarks.guess(5 * minute, 10 * minute, null, emptyList()))
        assertEquals(Span(270_000, 330_000), AdMarks.guess(5 * minute, 10 * minute, audio(), emptyList()))
    }

    @Test
    fun `the guess stays inside the episode`() {
        assertEquals(0L, AdMarks.guess(10_000, 10 * minute, null, emptyList()).startMs)
        assertEquals(10 * minute, AdMarks.guess(10 * minute - 5_000, 10 * minute, null, emptyList()).endMs)
    }

    @Test
    fun `the longest pause on each side is the edge`() {
        val hashes = audio(255_000L to 10, 280_000L to 3, 320_000L to 4, 345_000L to 12)
        val span = AdMarks.guess(5 * minute, 10 * minute, hashes, emptyList())
        assertNear(255_000, span.startMs)
        assertNear(345_000, span.endMs)
    }

    @Test
    fun `pauses right around the tap are inside the ad`() {
        val hashes = audio(298_000L to 20, 304_000L to 20)
        assertEquals(Span(270_000, 330_000), AdMarks.guess(5 * minute, 10 * minute, hashes, emptyList()))
    }

    @Test
    fun `known segments nearby are edges, before any pause`() {
        val hashes = audio(270_000L to 20, 350_000L to 20)
        val known = listOf(Span(200_000, 260_000), Span(340_000, 400_000, rejected = true))
        assertEquals(Span(260_000, 340_000), AdMarks.guess(5 * minute, 10 * minute, hashes, known))
    }

    @Test
    fun `a part is found only where it matches exactly`() {
        val hashes = audio()
        assertEquals(100, AdMarks.indexOf(hashes.copyOfRange(100, 400), hashes))
        assertEquals(-1, AdMarks.indexOf(hashes.copyOfRange(100, 400).also { it[299] = 0 }, hashes))
        assertEquals(-1, AdMarks.indexOf(hashes, hashes.copyOfRange(0, 10)))
    }

    @Test
    fun `a removed part maps to the same audio in another episode`() {
        val match = RepeatMatcher.Match(aStart = 10, aEnd = 100, bStart = 1010, bEnd = 1100)
        assertEquals(
            Span(Fingerprinter.timeMs(1080), Fingerprinter.timeMs(1100)),
            AdMarks.otherSide(match, 80, 200),
        )
        assertNull(AdMarks.otherSide(match, 100, 200))
    }

    @Test
    fun `found audio already marked by hand is not stored twice`() {
        val marks = listOf(Span(100_000, 160_000))
        assertEquals(emptyList(), SegmentMath.withoutMarked(listOf(Span(99_000, 161_000)), marks))
        assertEquals(listOf(Span(160_000, 190_000)), SegmentMath.withoutMarked(listOf(Span(100_000, 190_000)), marks))
        val rejected = Span(110_000, 150_000, rejected = true)
        assertEquals(listOf(rejected), SegmentMath.withoutMarked(listOf(rejected), marks))
    }
}
