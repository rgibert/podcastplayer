package ca.gibert.podcastplayer.adskip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdChaptersTest {

    @Test
    fun `recognises ad chapter titles`() {
        listOf(
            "Ad", "Ads", "Ad break", "AD BREAK 2", "Sponsor", "Sponsors: Acme", "A word from our sponsor",
            "Mid-roll", "Midroll", "Pre-roll ad", "Commercial", "Brought to you by Acme", "Advertisement",
            "Promo: other show",
        ).forEach { assertTrue(AdChapters.isAdTitle(it), it) }
    }

    @Test
    fun `ignores titles that only contain the letters`() {
        listOf(
            "Adam's story", "Address the issue", "Shadows", "Intro", "Ad-free bonus", "Loading", "Ahead",
            "Trades", null,
        ).forEach { assertFalse(AdChapters.isAdTitle(it), it.toString()) }
    }

    @Test
    fun `ad chapters end at the next chapter or the episode end`() {
        val chapters = listOf(
            Chapter(0, null, "Intro"),
            Chapter(60_000, null, "Sponsor"),
            Chapter(120_000, null, "Main topic"),
            Chapter(3_000_000, 3_030_000, "Ad"),
            Chapter(3_500_000, null, "Ads"),
        )
        assertEquals(
            listOf(
                TimeRange(60_000, 120_000, "Sponsor"),
                TimeRange(3_000_000, 3_030_000, "Ad"),
                TimeRange(3_500_000, 3_600_000, "Ads"),
            ),
            AdChapters.adRanges(chapters, durationMs = 3_600_000),
        )
    }

    @Test
    fun `unbounded last ad chapter is dropped without a duration, and implausible lengths are ignored`() {
        val chapters = listOf(
            Chapter(0, 2_000, "Ad"), // too short
            Chapter(10_000, 3_000_000, "Ad"), // too long
            Chapter(3_000_000, null, "Ad"),
        )
        assertEquals(emptyList(), AdChapters.adRanges(chapters, durationMs = null))
    }

    @Test
    fun `combine joins nearby spans and respects rejected ones`() {
        val existing = listOf(Span(0, 20_000, rejected = true), Span(100_000, 130_000))
        val incoming = listOf(
            Span(1_000, 19_000), // the rejected intro again
            Span(131_000, 160_000), // right after an existing ad
            Span(500_000, 530_000),
        )
        assertEquals(
            listOf(Span(0, 20_000, true), Span(100_000, 160_000), Span(500_000, 530_000)),
            SegmentMath.combine(existing, incoming),
        )
    }

    @Test
    fun `combine keeps a rejected intro separate from the ad next to it`() {
        val existing = listOf(Span(0, 20_000, rejected = true))
        val incoming = listOf(Span(21_000, 50_000))
        assertEquals(listOf(Span(0, 20_000, true), Span(21_000, 50_000)), SegmentMath.combine(existing, incoming))
    }

    @Test
    fun `mergeSame joins one ad found twice but keeps back-to-back ads apart`() {
        val spans = listOf(
            Span(100_000, 130_000), Span(100_800, 129_500), // ad 1, found by two episodes
            Span(129_700, 160_000), // ad 2, touching ad 1
            Span(160_000, 185_000), // ad 3
        )
        assertEquals(
            listOf(Span(100_000, 130_000), Span(129_700, 160_000), Span(160_000, 185_000)),
            SegmentMath.mergeSame(spans),
        )
    }

    @Test
    fun `subtract leaves the parts of a span not already covered`() {
        val known = listOf(Span(90_000, 130_000), Span(150_000, 160_000))
        assertEquals(
            listOf(Span(130_000, 150_000), Span(160_000, 190_000)),
            SegmentMath.subtract(Span(100_000, 190_000), known),
        )
        assertEquals(emptyList(), SegmentMath.subtract(Span(100_000, 120_000), known))
    }

    @Test
    fun `short repeats count only next to an ad, along a chain of them`() {
        val ads = listOf(Span(100_000, 130_000), Span(500_000, 530_000, rejected = true))
        val short = listOf(
            Span(130_800, 145_000), // right after the ad
            Span(145_500, 160_000), // after that one
            Span(300_000, 312_000), // on its own: a jingle
            Span(530_500, 545_000), // next to a rejected span only
        )
        assertEquals(listOf(short[0], short[1]), SegmentMath.nextToAds(short, ads))
        assertEquals(emptyList(), SegmentMath.nextToAds(short.drop(2), ads))
    }

    @Test
    fun `shortest ad falls back to the default and only lowers the catalog floor`() {
        assertEquals(AdSkipRepository.MIN_REPEAT_MS, AdSkipRepository.minRepeatMs(null))
        assertEquals(AdSkipRepository.MIN_REPEAT_MS, AdSkipRepository.minRepeatMs(3))
        assertEquals(37_000, AdSkipRepository.minRepeatMs(37))
        val default = AdSkipRepository.MIN_REPEAT_MS / Fingerprinter.HOP_MS
        assertEquals(AdSkipRepository.CATALOG_MIN_FRAMES, AdSkipRepository.catalogMinFrames(default))
        assertEquals(AdSkipRepository.CATALOG_MIN_FRAMES, AdSkipRepository.catalogMinFrames(60_000 / Fingerprinter.HOP_MS))
        assertEquals(10_000 / Fingerprinter.HOP_MS, AdSkipRepository.catalogMinFrames(10_000 / Fingerprinter.HOP_MS))
    }
}
