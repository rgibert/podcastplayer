package ca.gibert.podcastplayer.playback

import androidx.media3.common.PlaybackException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackErrorsTest {
    @Test
    fun classifiesNetworkErrors() {
        assertTrue(PlaybackErrors.isNetwork(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertTrue(PlaybackErrors.isNetwork(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertFalse(PlaybackErrors.isNetwork(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
        assertFalse(PlaybackErrors.isNetwork(PlaybackException.ERROR_CODE_DECODING_FAILED))
    }

    @Test
    fun describesErrors() {
        assertEquals(
            "Couldn't load this episode. Check your connection and try again.",
            PlaybackErrors.userMessage(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT),
        )
        assertEquals(
            "This episode's audio isn't available from the podcast's server.",
            PlaybackErrors.userMessage(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS),
        )
        assertEquals(
            "This episode's audio format isn't supported on this device.",
            PlaybackErrors.userMessage(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED),
        )
        assertEquals(
            "This episode's audio format isn't supported on this device.",
            PlaybackErrors.userMessage(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED),
        )
        assertEquals("Playback failed. Try again.", PlaybackErrors.userMessage(PlaybackException.ERROR_CODE_UNSPECIFIED))
    }
}
