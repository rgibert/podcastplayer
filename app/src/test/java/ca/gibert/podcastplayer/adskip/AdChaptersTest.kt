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
}
