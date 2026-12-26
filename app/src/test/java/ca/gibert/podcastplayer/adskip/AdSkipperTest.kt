package ca.gibert.podcastplayer.adskip

import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.EpisodeSegmentEntity
import ca.gibert.podcastplayer.data.db.SegmentSource
import ca.gibert.podcastplayer.data.db.resolve
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdSkipperTest {
    private val rejected = mutableListOf<Long>()
    private val seeks = mutableListOf<Long>()
    private val skipper = AdSkipper(CoroutineScope(Dispatchers.Unconfined), rejectSegment = { rejected += it }).also {
        it.attach { ms -> seeks += ms }
    }
    private val ad = EpisodeSegmentEntity(id = 7, episodeId = 1, startMs = 60_000, endMs = 120_000, source = SegmentSource.REPEAT)

    @Test
    fun `auto mode skips an ad once as it starts, and undo plays it`() {
        skipper.bind(1, listOf(ad), AdSkipMode.AUTO)
        assertFalse(skipper.onPosition(59_000))
        assertTrue(skipper.onPosition(60_400))
        assertEquals(listOf(120_000L), seeks)
        val event = skipper.lastSkip.value!!
        skipper.undo(event)
        assertEquals(listOf(120_000L, 60_000L), seeks)
        // Back at the start after undo: it plays, with a Skip button.
        assertFalse(skipper.onPosition(60_200))
        assertEquals(ad, skipper.active.value?.segment)
    }

    @Test
    fun `scrubbing into the middle of an ad shows the button instead of skipping`() {
        skipper.bind(1, listOf(ad), AdSkipMode.AUTO)
        assertFalse(skipper.onPosition(90_000))
        assertEquals(ad, skipper.active.value?.segment)
        skipper.skipActive()
        assertEquals(listOf(120_000L), seeks)
        assertNull(skipper.active.value)
    }

    @Test
    fun `a pre-roll is skipped when the intro skip starts playback inside it`() {
        val preroll = ad.copy(id = 11, startMs = 0, endMs = 45_000)
        skipper.bind(1, listOf(preroll), AdSkipMode.AUTO)
        assertTrue(skipper.onPosition(10_200))
        assertEquals(listOf(45_000L), seeks)
    }

    @Test
    fun `an ad whose segment arrives late is still skipped if playback ran into it`() {
        val preroll = ad.copy(id = 12, startMs = 0, endMs = 45_000)
        skipper.bind(1, emptyList(), AdSkipMode.AUTO)
        assertFalse(skipper.onPosition(200))
        assertFalse(skipper.onPosition(6_000))
        skipper.bind(1, listOf(preroll), AdSkipMode.AUTO)
        assertTrue(skipper.onPosition(6_250))
        assertEquals(listOf(45_000L), seeks)
    }

    @Test
    fun `seeking into a pre-roll does not skip it`() {
        val preroll = ad.copy(id = 13, startMs = 0, endMs = 45_000)
        skipper.bind(1, listOf(preroll), AdSkipMode.AUTO)
        skipper.onSeek(20_000)
        assertFalse(skipper.onPosition(20_000))
        assertEquals(preroll, skipper.active.value?.segment)
        assertEquals(emptyList(), seeks)
    }

    @Test
    fun `seeking into the middle of a later ad does not skip it`() {
        skipper.bind(1, listOf(ad), AdSkipMode.AUTO)
        assertFalse(skipper.onPosition(1_000))
        skipper.onSeek(90_000)
        assertFalse(skipper.onPosition(90_000))
        assertEquals(emptyList(), seeks)
    }

    @Test
    fun `playing the same episode again skips its pre-roll again`() {
        val preroll = ad.copy(id = 14, startMs = 0, endMs = 45_000)
        skipper.load(1)
        skipper.bind(1, listOf(preroll), AdSkipMode.AUTO)
        assertTrue(skipper.onPosition(100))
        skipper.load(1)
        assertTrue(skipper.onPosition(100))
        assertEquals(listOf(45_000L, 45_000L), seeks)
    }

    @Test
    fun `a new episode doesn't use the previous one's ads before its own arrive`() {
        val preroll = ad.copy(id = 15, startMs = 0, endMs = 45_000)
        skipper.bind(1, listOf(ad), AdSkipMode.AUTO)
        assertFalse(skipper.onPosition(90_000))
        skipper.load(2)
        assertFalse(skipper.onPosition(100))
        skipper.bind(2, listOf(preroll.copy(episodeId = 2)), AdSkipMode.AUTO)
        assertTrue(skipper.onPosition(1_200))
        assertEquals(listOf(45_000L), seeks)
    }

    @Test
    fun `button mode never skips by itself`() {
        skipper.bind(1, listOf(ad), AdSkipMode.BUTTON)
        assertFalse(skipper.onPosition(60_000))
        assertEquals(emptyList(), seeks)
        assertEquals(120_000L, skipper.segmentEndAt(80_000))
        assertFalse(skipper.onPosition(130_000))
        assertNull(skipper.active.value)
    }

    @Test
    fun `rejected and off segments are ignored`() {
        skipper.bind(1, listOf(ad), AdSkipMode.BUTTON)
        skipper.onPosition(61_000)
        skipper.reject(ad)
        assertEquals(listOf(7L), rejected)
        assertNull(skipper.active.value)
        assertNull(skipper.segmentEndAt(61_000))

        skipper.bind(1, listOf(ad.copy(id = 8)), AdSkipMode.OFF)
        assertFalse(skipper.onPosition(60_100))
        assertNull(skipper.segmentEndAt(60_100))
        skipper.bind(1, listOf(ad.copy(id = 9, rejected = true)), AdSkipMode.AUTO)
        assertFalse(skipper.onPosition(60_100))
    }

    @Test
    fun `a podcast's own mode wins, and Default follows the global one`() {
        assertEquals(AdSkipMode.AUTO, AdSkipMode.DEFAULT.resolve(AdSkipMode.AUTO))
        assertEquals(AdSkipMode.OFF, AdSkipMode.OFF.resolve(AdSkipMode.AUTO))
        assertEquals(AdSkipMode.BUTTON, AdSkipMode.BUTTON.resolve(AdSkipMode.OFF))
        assertEquals(AdSkipMode.OFF, AdSkipMode.DEFAULT.resolve(AdSkipMode.DEFAULT))
    }

    @Test
    fun `back-to-back ads are skipped in one jump, even when they overlap or have small gaps`() {
        val ads = listOf(
            ad,
            ad.copy(id = 8, startMs = 121_500, endMs = 150_000), // 1.5 s after the first
            ad.copy(id = 9, startMs = 140_000, endMs = 175_000, source = SegmentSource.CHAPTER_FEED), // overlaps
            ad.copy(id = 10, startMs = 200_000, endMs = 230_000), // a later break
        )
        skipper.bind(1, ads, AdSkipMode.AUTO)
        assertTrue(skipper.onPosition(60_300))
        assertEquals(listOf(175_000L), seeks)
        assertEquals(115_000L, skipper.lastSkip.value!!.lengthMs)
        // Nothing left to skip where it landed; the next break is skipped by itself.
        assertFalse(skipper.onPosition(175_100))
        assertTrue(skipper.onPosition(200_200))
        assertEquals(listOf(175_000L, 230_000L), seeks)
        // Skip forward and the Skip button cover the whole break too.
        assertEquals(175_000L, skipper.segmentEndAt(90_000))
    }

    @Test
    fun `an ad that began under an overlapping one is still skipped as it starts`() {
        val chapter = ad.copy(id = 8, startMs = 50_000, endMs = 100_000, source = SegmentSource.CHAPTER_FEED)
        skipper.bind(1, listOf(chapter, ad.copy(startMs = 95_000, endMs = 125_000)), AdSkipMode.BUTTON)
        skipper.onPosition(70_000) // scrubbed into the chapter: no automatic skip
        skipper.bind(1, listOf(chapter, ad.copy(startMs = 95_000, endMs = 125_000)), AdSkipMode.AUTO)
        assertTrue(skipper.onPosition(95_400))
        assertEquals(listOf(125_000L), seeks)
    }

    @Test
    fun `undo of a break plays all of it`() {
        val second = ad.copy(id = 8, startMs = 120_000, endMs = 150_000)
        skipper.bind(1, listOf(ad, second), AdSkipMode.AUTO)
        assertTrue(skipper.onPosition(60_100))
        skipper.undo(skipper.lastSkip.value!!)
        assertEquals(listOf(150_000L, 60_000L), seeks)
        assertFalse(skipper.onPosition(60_200))
        assertFalse(skipper.onPosition(120_100))
        assertEquals(second, skipper.active.value?.segment)
    }

    @Test
    fun `a skip-forward tap that lands in the middle of an ad still skips it`() {
        // A pre-roll, an ad that wasn't detected, then one that was: the listener taps skip
        // forward through the undetected one and lands 6 s into the next.
        val preRoll = ad.copy(id = 7, startMs = 1_000, endMs = 82_000)
        val next = ad.copy(id = 8, startMs = 110_000, endMs = 155_000)
        skipper.bind(1, listOf(preRoll, next), AdSkipMode.AUTO)
        assertTrue(skipper.onPosition(1_200))
        skipper.onSeek(82_000, fromMs = 1_200)
        assertFalse(skipper.onPosition(86_000))
        skipper.onSeek(116_000, fromMs = 86_000)
        assertTrue(skipper.onPosition(116_000))
        assertEquals(listOf(82_000L, 155_000L), seeks)
    }

    @Test
    fun `scrubbing far forward into an ad, or back into one, still only shows the button`() {
        val later = ad.copy(startMs = 600_000, endMs = 660_000)
        skipper.bind(1, listOf(later), AdSkipMode.AUTO)
        skipper.onPosition(10_000)
        skipper.onSeek(620_000, fromMs = 10_000) // a scrub, not a skip-forward tap
        assertFalse(skipper.onPosition(620_000))
        skipper.onSeek(630_000, fromMs = 700_000) // back from after it
        assertFalse(skipper.onPosition(630_000))
        assertEquals(later, skipper.active.value?.segment)
        assertTrue(seeks.isEmpty())
    }

    @Test
    fun `an unresolved Default is treated as off`() {
        skipper.bind(1, listOf(ad), AdSkipMode.DEFAULT)
        assertFalse(skipper.onPosition(60_100))
        assertNull(skipper.segmentEndAt(60_100))
    }

    @Test
    fun `a marked ad is jumped once, with the known ad right after it, and undo returns to the tap`() {
        val marked = ad.copy(id = 20, source = SegmentSource.MANUAL)
        val next = ad.copy(id = 21, startMs = 121_000, endMs = 150_000)
        skipper.bind(1, listOf(next), AdSkipMode.AUTO)
        assertFalse(skipper.onPosition(50_000))
        skipper.holdAutoSkip(true)
        // The mark reaches the skipper before the jump: it must not be skipped a second time.
        skipper.bind(1, listOf(marked, next), AdSkipMode.AUTO)
        assertFalse(skipper.onPosition(90_000))
        skipper.skipMarked(marked)
        skipper.holdAutoSkip(false)
        assertEquals(listOf(150_000L), seeks)
        assertNull(skipper.lastSkip.value)
        skipper.returnTo(1, 90_000)
        assertFalse(skipper.onPosition(90_000))
        skipper.returnTo(2, 5_000)
        assertEquals(listOf(150_000L, 90_000L), seeks)
    }
}
