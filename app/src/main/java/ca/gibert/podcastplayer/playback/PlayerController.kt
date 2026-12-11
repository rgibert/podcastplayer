package ca.gibert.podcastplayer.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.C
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import ca.gibert.podcastplayer.data.repo.QueueRepository
import ca.gibert.podcastplayer.data.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PlayerUiState(
    val episodeId: Long? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val hasMedia: Boolean = false,
)

/**
 * UI-side handle on the playback service, through a Media3 MediaController.
 * App-scoped so the mini player survives screen changes.
 */
@OptIn(UnstableApi::class)
class PlayerController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mediaItems: MediaItemFactory,
    private val queue: QueueRepository,
    private val settings: SettingsStore,
) {
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 1)

    /** User-facing playback error messages. Reported to Sentry by PlaybackService, not here. */
    val errors: SharedFlow<String> = _errors.asSharedFlow()

    /** Shows a playback problem the player itself didn't raise (e.g. a stall). */
    fun showError(message: String) {
        _errors.tryEmit(message)
    }

    private val _finishRequests = MutableSharedFlow<Long>(extraBufferCapacity = 1)

    /** Loaded episodes marked played; PlaybackService finishes them and moves on to Up Next. */
    val finishRequests: SharedFlow<Long> = _finishRequests.asSharedFlow()

    /**
     * Hands [episodeId] to the playback service to mark played and move on from if it's the
     * loaded episode. Returns false when it isn't loaded (or the service isn't running): mark it
     * played directly.
     */
    fun finishIfLoaded(episodeId: Long): Boolean {
        val s = _state.value
        if (!s.hasMedia || s.episodeId != episodeId) return false
        return _finishRequests.subscriptionCount.value > 0 && _finishRequests.tryEmit(episodeId)
    }

    private var controller: MediaController? = null
    private val connectLock = Mutex()
    private var ticker: Job? = null

    init {
        // Show the last episode in the mini player even before playback starts.
        scope.launch {
            val last = settings.current().lastEpisodeId
            if (last != null && _state.value.episodeId == null) _state.update { it.copy(episodeId = last) }
        }
    }

    private suspend fun controller(): MediaController = connectLock.withLock {
        controller?.let { return it }
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val c = MediaController.Builder(context, token).buildAsync().await()
        c.addListener(listener)
        controller = c
        sync(c)
        c
    }

    /** Connects eagerly so state reflects an already-running service. */
    fun connect() {
        scope.launch { runCatching { controller() } }
    }

    fun play(episodeId: Long, startPositionMs: Long? = null) {
        scope.launch {
            val c = controller()
            if (c.currentMediaItem?.mediaId == episodeId.toString() && c.playbackState != Player.STATE_ENDED) {
                startPositionMs?.let { c.seekTo(it) }
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                c.play()
                return@launch
            }
            // Played from Up Next over another episode: that one becomes next instead of being lost.
            val interrupted = c.currentMediaItem?.mediaId?.toLongOrNull()
                ?.takeIf { c.playbackState != Player.STATE_ENDED }
            queue.takeForPlayback(episodeId, interrupted)
            val start = startPositionMs ?: mediaItems.startPosition(episodeId)
            c.setMediaItem(MediaItem.Builder().setMediaId(episodeId.toString()).build(), start)
            c.prepare()
            c.play()
        }
    }

    fun togglePlayPause() {
        scope.launch {
            val c = controller()
            when {
                c.isPlaying -> c.pause()
                c.mediaItemCount == 0 -> _state.value.episodeId?.let { play(it) }
                c.playbackState == Player.STATE_ENDED -> _state.value.episodeId?.let { play(it) }
                else -> {
                    if (c.playbackState == Player.STATE_IDLE) c.prepare()
                    c.play()
                }
            }
        }
    }

    fun pause() = scope.launch { controller().pause() }

    fun seekTo(positionMs: Long) = scope.launch {
        controller().seekTo(positionMs)
        _state.update { it.copy(positionMs = positionMs) }
    }

    fun skipBack() = scope.launch { controller().seekBack() }

    fun skipForward() = scope.launch { controller().seekForward() }

    /** Plays the next Up Next episode immediately (current one keeps its position). */
    fun playNextFromQueue() = scope.launch {
        queue.pop()?.let { play(it) }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            sync(player)
        }

        override fun onPlayerError(error: PlaybackException) {
            _errors.tryEmit(PlaybackErrors.userMessage(error.errorCode))
        }
    }

    private fun sync(p: Player) {
        val id = p.currentMediaItem?.mediaId?.toLongOrNull()
        _state.update {
            it.copy(
                episodeId = when {
                    id != null -> id
                    // The service cleared the player (Up Next ran out): nothing to show.
                    it.hasMedia && p.mediaItemCount == 0 -> null
                    else -> it.episodeId
                },
                hasMedia = p.mediaItemCount > 0,
                isPlaying = p.isPlaying,
                isBuffering = p.playbackState == Player.STATE_BUFFERING,
                positionMs = p.currentPosition.coerceAtLeast(0),
                durationMs = p.duration.takeIf { d -> d != C.TIME_UNSET && d > 0 } ?: 0,
            )
        }
        if (p.isPlaying) startTicker(p) else ticker?.cancel()
    }

    private fun startTicker(p: Player) {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                _state.update {
                    it.copy(
                        positionMs = p.currentPosition.coerceAtLeast(0),
                        durationMs = p.duration.takeIf { d -> d != C.TIME_UNSET && d > 0 } ?: it.durationMs,
                    )
                }
                delay(500)
            }
        }
    }
}
