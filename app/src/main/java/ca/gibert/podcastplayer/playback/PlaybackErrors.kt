package ca.gibert.podcastplayer.playback

import androidx.media3.common.PlaybackException

/** How playback failures are classified for reporting and described to the user. */
object PlaybackErrors {

    /** Errors caused by the connection rather than the episode itself; these are throttled in reports. */
    private val NETWORK = setOf(
        PlaybackException.ERROR_CODE_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    )

    private val UNAVAILABLE = setOf(
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
    )

    private val CONNECTION = setOf(
        PlaybackException.ERROR_CODE_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    )

    const val STALLED = "This episode is taking too long to load. Check your connection and try again."
    const val NOT_FOUND = "This episode couldn't be found. Try refreshing the podcast."

    fun isNetwork(errorCode: Int): Boolean = errorCode in NETWORK

    fun userMessage(errorCode: Int): String = when {
        errorCode in CONNECTION -> "Couldn't load this episode. Check your connection and try again."
        errorCode in UNAVAILABLE -> "This episode's audio isn't available from the podcast's server."
        errorCode in 3000..4999 -> "This episode's audio format isn't supported on this device."
        else -> "Playback failed. Try again."
    }
}
