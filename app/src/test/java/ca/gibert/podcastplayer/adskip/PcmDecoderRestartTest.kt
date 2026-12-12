package ca.gibert.podcastplayer.adskip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PcmDecoderRestartTest {

    @Test
    fun `a first failure carries on from the hashes so far`() {
        assertEquals(PcmDecoder.NO_SKIP, PcmDecoder.nextRestart(0, 5_000_000, PcmDecoder.NO_SKIP))
    }

    @Test
    fun `a failure at a new place carries on without skipping`() {
        assertEquals(PcmDecoder.NO_SKIP, PcmDecoder.nextRestart(1, 9_000_000, 5_000_000))
    }

    @Test
    fun `failing twice on the same frame skips past it`() {
        assertEquals(5_000_000L, PcmDecoder.nextRestart(1, 5_000_000, 5_000_000))
    }

    @Test
    fun `a failure before any input never counts as the same frame`() {
        assertEquals(PcmDecoder.NO_SKIP, PcmDecoder.nextRestart(1, PcmDecoder.NO_SKIP, PcmDecoder.NO_SKIP))
    }

    @Test
    fun `gives up once the restarts are used up`() {
        assertNull(PcmDecoder.nextRestart(PcmDecoder.MAX_CODEC_RESTARTS, 5_000_000, 1_000_000))
    }
}
