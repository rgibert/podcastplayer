package ca.gibert.podcastplayer.adskip

import kotlin.test.Test
import kotlin.test.assertEquals

class CatalogSplitTest {
    private val min = 200L // hashes

    @Test
    fun `an entry the segment covers is changed whole`() {
        val (inside, outside) = SegmentMath.splitByCover(1_000, listOf(Span(0, 1_000)), min)
        assertEquals(listOf(Span(0, 1_000)), inside)
        assertEquals(emptyList(), outside)
    }

    @Test
    fun `a sliver left over is too short to keep apart, so the whole entry changes`() {
        val (inside, outside) = SegmentMath.splitByCover(1_000, listOf(Span(50, 990)), min)
        assertEquals(listOf(Span(0, 1_000)), inside)
        assertEquals(emptyList(), outside)
    }

    @Test
    fun `an intro and the ad after it are split where the rejected intro ends`() {
        // Rejecting the intro (the first 400 hashes) must leave the ad after it an ad.
        val (inside, outside) = SegmentMath.splitByCover(1_000, listOf(Span(0, 400)), min)
        assertEquals(listOf(Span(0, 400)), inside)
        assertEquals(listOf(Span(400, 1_000)), outside)
    }

    @Test
    fun `an ad in the middle of a break keeps the ads on both sides`() {
        val (inside, outside) = SegmentMath.splitByCover(1_500, listOf(Span(500, 700), Span(690, 900)), min)
        assertEquals(listOf(Span(500, 900)), inside)
        assertEquals(listOf(Span(0, 500), Span(900, 1_500)), outside)
    }

    @Test
    fun `covered pieces too short to stand alone change nothing`() {
        val (inside, outside) = SegmentMath.splitByCover(1_000, listOf(Span(0, 100)), min)
        assertEquals(emptyList(), inside)
        assertEquals(listOf(Span(100, 1_000)), outside)
    }
}
