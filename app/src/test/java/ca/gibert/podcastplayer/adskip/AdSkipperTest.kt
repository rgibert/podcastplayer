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
    private val skipper = AdSkipper(CoroutineScope(Dispatchers.Unconfined)) { rejected += it }.also {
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
    fun `an unresolved Default is treated as off`() {
        skipper.bind(1, listOf(ad), AdSkipMode.DEFAULT)
        assertFalse(skipper.onPosition(60_100))
        assertNull(skipper.segmentEndAt(60_100))
    }
}
