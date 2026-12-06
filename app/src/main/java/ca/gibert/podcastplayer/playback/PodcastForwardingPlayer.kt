package ca.gibert.podcastplayer.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * Podcast-flavoured player wrapper:
 * - next/previous (notification, headset, Bluetooth, car) become skip forward/back,
 * - skip intervals come from settings at call time,
 * - skip forward inside a detected ad jumps to the end of the ad ([segmentEndAt]),
 * - [beforeItemChange] runs before the loaded episode is replaced, so the
 *   outgoing episode's position can be saved.
 */
@OptIn(UnstableApi::class)
class PodcastForwardingPlayer(
    player: Player,
    private val skipBackMs: () -> Long,
    private val skipForwardMs: () -> Long,
    private val beforeItemChange: () -> Unit,
    private val segmentEndAt: (Long) -> Long? = { null },
) : ForwardingPlayer(player) {

    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon()
            .addAll(
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            )
            .build()

    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

    override fun getSeekBackIncrement(): Long = skipBackMs()
    override fun getSeekForwardIncrement(): Long = skipForwardMs()

    override fun seekBack() {
        seekTo((currentPosition - skipBackMs()).coerceAtLeast(0))
    }

    override fun seekForward() {
        val adEnd = segmentEndAt(currentPosition)
        if (adEnd != null && adEnd > currentPosition) {
            seekTo(adEnd)
            return
        }
        val target = currentPosition + skipForwardMs()
        val d = duration
        seekTo(if (d != C.TIME_UNSET && d > 0) target.coerceAtMost(d - 1000).coerceAtLeast(0) else target)
    }

    override fun seekToNext() = seekForward()
    override fun seekToNextMediaItem() = seekForward()
    override fun seekToPrevious() = seekBack()
    override fun seekToPreviousMediaItem() = seekBack()
    override fun hasNextMediaItem(): Boolean = true
    override fun hasPreviousMediaItem(): Boolean = true

    override fun setMediaItem(mediaItem: MediaItem) {
        beforeItemChange()
        super.setMediaItem(mediaItem)
    }

    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) {
        beforeItemChange()
        super.setMediaItem(mediaItem, startPositionMs)
    }

    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) {
        beforeItemChange()
        super.setMediaItem(mediaItem, resetPosition)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>) {
        beforeItemChange()
        super.setMediaItems(mediaItems)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        beforeItemChange()
        super.setMediaItems(mediaItems, resetPosition)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) {
        beforeItemChange()
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }
}
