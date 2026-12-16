package ca.gibert.podcastplayer.playback

import android.app.PendingIntent
import android.content.Intent
import android.media.audiofx.LoudnessEnhancer
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.extractor.metadata.id3.ChapterFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import ca.gibert.podcastplayer.AppContainer
import ca.gibert.podcastplayer.MainActivity
import ca.gibert.podcastplayer.PodcastPlayerApp
import ca.gibert.podcastplayer.data.db.DownloadStatus
import ca.gibert.podcastplayer.adskip.Chapter
import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.EpisodeSegmentEntity
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.data.settings.PlaybackEffects
import ca.gibert.podcastplayer.monitoring.ErrorReports
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import io.sentry.Sentry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private lateinit var container: AppContainer
    private lateinit var exo: ExoPlayer
    private lateinit var player: PodcastForwardingPlayer
    private var session: MediaSession? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val currentEpisodeId = MutableStateFlow<Long?>(null)
    @Volatile private var settings = AppSettings()
    private var enhancer: LoudnessEnhancer? = null
    private var boostEnabled = false
    private var tickJob: Job? = null
    private var adJob: Job? = null
    private var id3ChaptersFor: Long? = null
    private var endedHandledFor: Long? = null

    /** The loaded episode, when it finished and was held there instead of moving on to Up Next. */
    private var heldAtEnd: Long? = null

    /** Waits for the streaming episode's download, then swaps it in. */
    private var handoffJob: Job? = null

    /** Loaded episode whose download was deleted while it played: stream it without downloading it again. */
    private var streamOnlyFor: Long? = null

    /** Set while a stream is being swapped for its download, so the brief stop isn't saved as a pause. */
    private var handingOff = false

    private lateinit var startMonitor: PlaybackStartMonitor

    override fun onCreate() {
        super.onCreate()
        container = (application as PodcastPlayerApp).container

        val dataSourceFactory = DefaultDataSource.Factory(
            this,
            OkHttpDataSource.Factory(container.streamClient).setUserAgent(container.userAgent),
        )
        startMonitor = PlaybackStartMonitor(scope) { source, host -> onStall(source, host) }
        exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player = PodcastForwardingPlayer(
            exo,
            skipBackMs = { settings.skipBackSec * 1000L },
            skipForwardMs = { settings.skipForwardSec * 1000L },
            beforeItemChange = ::saveOutgoing,
            segmentEndAt = { container.adSkipper.segmentEndAt(it) },
        )
        exo.addListener(listener)
        container.sleepTimer.attach(player)
        container.adSkipper.attach { exo.seekTo(it) }

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setCallback(SessionCallback())
            .setSessionActivity(openApp)
            .setMediaButtonPreferences(skipButtons(settings))
            .build()

        observeSettingsAndEffects()
        observeAdSegments()
        scope.launch {
            container.player.finishRequests.collect { id ->
                if (currentEpisodeId.value == id) handleEnded(byUser = true)
                else container.podcasts.markPlayed(listOf(id))
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!exo.playWhenReady || exo.mediaItemCount == 0) {
            saveOutgoing()
            stopSelf()
        }
    }

    override fun onDestroy() {
        saveOutgoing()
        container.sleepTimer.detach()
        container.adSkipper.detach()
        tickJob?.cancel()
        handoffJob?.cancel()
        startMonitor.cancel()
        adJob?.cancel()
        enhancer?.release()
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    // ---- Effects ----

    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    private fun observeSettingsAndEffects() {
        val podcastSettings = currentEpisodeId.flatMapLatest { id ->
            if (id == null) {
                flowOf(null)
            } else {
                kotlinx.coroutines.flow.flow {
                    emit(container.mediaItems.podcastSettingsFor(id))
                }.flatMapLatest { ps ->
                    if (ps == null) flowOf(null) else container.podcasts.podcastSettings(ps.podcastId)
                }
            }
        }
        scope.launch {
            launch {
                container.settings.settings
                    .distinctUntilChanged { a, b ->
                        a.skipBackSec == b.skipBackSec && a.skipForwardSec == b.skipForwardSec
                    }
                    .collect { session?.setMediaButtonPreferences(skipButtons(it)) }
            }
            combine(container.settings.settings, podcastSettings) { s, ps ->
                settings = s
                container.mediaItems.resolveEffects(s.effects, ps)
            }.distinctUntilChanged().collect { applyEffects(it) }
        }
    }

    private fun applyEffects(effects: PlaybackEffects) {
        exo.playbackParameters = PlaybackParameters(effects.speed.coerceIn(0.5f, 3.0f))
        exo.skipSilenceEnabled = effects.trimSilence
        boostEnabled = effects.volumeBoost
        updateEnhancer(exo.audioSessionId)
    }

    private fun updateEnhancer(audioSessionId: Int) {
        try {
            if (!boostEnabled) {
                enhancer?.setEnabled(false)
                return
            }
            if (audioSessionId == C.AUDIO_SESSION_ID_UNSET) return
            val e = enhancer ?: LoudnessEnhancer(audioSessionId).also { enhancer = it }
            e.setTargetGain(BOOST_GAIN_MB)
            e.setEnabled(true)
        } catch (e: RuntimeException) {
            // Some devices don't support the effect; boost silently does nothing.
            Sentry.captureException(e)
            enhancer = null
        }
    }

    // ---- Notification / lock screen buttons ----

    /**
     * Skip back/forward in the previous/next positions, drawn as circular arrows
     * (with the interval in them when Media3 has a matching icon) rather than the
     * default bar-and-triangle previous/next track icons.
     */
    private fun skipButtons(s: AppSettings): ImmutableList<CommandButton> = ImmutableList.of(
        CommandButton.Builder(skipBackIcon(s.skipBackSec))
            .setDisplayName("Skip back ${s.skipBackSec} seconds")
            .setPlayerCommand(Player.COMMAND_SEEK_BACK)
            .setSlots(CommandButton.SLOT_BACK)
            .build(),
        CommandButton.Builder(skipForwardIcon(s.skipForwardSec))
            .setDisplayName("Skip forward ${s.skipForwardSec} seconds")
            .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
            .setSlots(CommandButton.SLOT_FORWARD)
            .build(),
    )

    private fun skipBackIcon(sec: Int): Int = when (sec) {
        5 -> CommandButton.ICON_SKIP_BACK_5
        10 -> CommandButton.ICON_SKIP_BACK_10
        15 -> CommandButton.ICON_SKIP_BACK_15
        30 -> CommandButton.ICON_SKIP_BACK_30
        else -> CommandButton.ICON_SKIP_BACK
    }

    private fun skipForwardIcon(sec: Int): Int = when (sec) {
        5 -> CommandButton.ICON_SKIP_FORWARD_5
        10 -> CommandButton.ICON_SKIP_FORWARD_10
        15 -> CommandButton.ICON_SKIP_FORWARD_15
        30 -> CommandButton.ICON_SKIP_FORWARD_30
        else -> CommandButton.ICON_SKIP_FORWARD
    }

    // ---- Commercial skip ----

    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    private fun observeAdSegments() {
        scope.launch {
            currentEpisodeId.flatMapLatest { id ->
                if (id == null) {
                    flowOf<Triple<Long?, List<EpisodeSegmentEntity>, AdSkipMode>>(Triple(null, emptyList(), AdSkipMode.OFF))
                } else {
                    val mode = kotlinx.coroutines.flow.flow {
                        emit(container.db.episodeDao().get(id)?.podcastId)
                    }.flatMapLatest { podcastId ->
                        if (podcastId == null) flowOf(AdSkipMode.OFF) else container.adSkipRepository.modeForPodcastFlow(podcastId)
                    }
                    combine(container.adSkipRepository.segments(id), mode) { segments, m ->
                        Triple<Long?, List<EpisodeSegmentEntity>, AdSkipMode>(id, segments, m)
                    }
                }
            }.collect { (id, segments, mode) ->
                container.adSkipper.bind(id, segments, mode)
                if (exo.isPlaying) startAdWatch()
            }
        }
    }

    /** Fetches the feed's chapters file when an episode of an ad-skipping podcast loads. */
    private fun loadFeedChapters(episodeId: Long) {
        container.appScope.launch {
            try {
                if (container.adSkipRepository.modeFor(episodeId) != AdSkipMode.OFF) {
                    container.adSkipRepository.loadFeedChapters(episodeId)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "ad_chapters")
            }
        }
    }

    /** Ad chapters from the ID3 tags of MP3 files (streamed or downloaded). */
    private fun readId3Chapters(tracks: Tracks) {
        val id = currentEpisodeId.value ?: return
        if (id3ChaptersFor == id) return
        val chapters = mutableListOf<Chapter>()
        for (group in tracks.groups) {
            for (i in 0 until group.length) {
                val metadata = group.getTrackFormat(i).metadata ?: continue
                for (k in 0 until metadata.length()) {
                    val frame = metadata.get(k) as? ChapterFrame ?: continue
                    val title = (0 until frame.subFrameCount)
                        .map { frame.getSubFrame(it) }
                        .filterIsInstance<TextInformationFrame>()
                        .firstOrNull { it.id == "TIT2" }
                        ?.values?.firstOrNull()
                    val end = frame.endTimeMs.toLong().takeIf { it > frame.startTimeMs }
                    chapters += Chapter(frame.startTimeMs.toLong(), end, title)
                }
            }
        }
        if (chapters.isEmpty()) return
        id3ChaptersFor = id
        val duration = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        container.appScope.launch {
            container.adSkipRepository.saveId3Chapters(id, chapters.distinct(), duration)
        }
    }

    /** Polls the position while playing so ads are skipped close to where they start. */
    private fun startAdWatch() {
        if (adJob?.isActive == true) return
        adJob = scope.launch {
            while (isActive) {
                container.adSkipper.onPosition(exo.currentPosition)
                delay(AD_POLL_MS)
            }
        }
    }

    // ---- Progress ----

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val id = mediaItem?.mediaId?.toLongOrNull()
            // A swap between stream and download is the same playback carrying on.
            if (!handingOff) container.adSkipper.load(id)
            currentEpisodeId.value = id
            endedHandledFor = null
            heldAtEnd = null
            if (id != null) {
                scope.launch { container.settings.update { it.copy(lastEpisodeId = id) } }
                loadFeedChapters(id)
            }
            watchForDownload(mediaItem)
            if (exo.playWhenReady && mediaItem != null) beginStart(mediaItem) else startMonitor.cancel()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            when {
                !playWhenReady -> startMonitor.cancel()
                // Resuming an already-loaded episode starts at once; only time real loads.
                exo.playbackState != Player.STATE_READY && !startMonitor.isActive ->
                    exo.currentMediaItem?.let { beginStart(it) }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                handingOff = false
                // Played again after it was finished (e.g. marked played while paused).
                if (endedHandledFor == currentEpisodeId.value) endedHandledFor = null
                startMonitor.started()
                startTicker()
                startAdWatch()
            } else {
                tickJob?.cancel()
                adJob?.cancel()
                if (!handingOff) saveCurrent(playing = false)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) handingOff = false
            if (playbackState == Player.STATE_ENDED) handleEnded()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                container.adSkipper.onSeek(newPosition.positionMs, fromMs = oldPosition.positionMs)
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            readId3Chapters(tracks)
        }

        override fun onPlayerError(error: PlaybackException) {
            handingOff = false
            startMonitor.failed()
            val failed = exo.currentMediaItem
            val failedId = failed?.mediaId?.toLongOrNull()
            if (error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND &&
                failed != null && failedId != null && !MediaItemFactory.isStream(failed)
            ) {
                // The download was deleted before the watcher below could swap it out.
                Sentry.addBreadcrumb("Downloaded file missing; switching to the stream", "playback")
                scope.launch { switchToStream(failedId) }
                return
            }
            // The UI shows the message (PlayerController); this side has the full cause chain.
            val status = generateSequence<Throwable>(error) { it.cause }.take(10)
                .firstNotNullOfOrNull { (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }
            ErrorReports.handled(
                error,
                "playback",
                url = exo.currentMediaItem?.localConfiguration?.uri?.toString(),
                network = PlaybackErrors.isNetwork(error.errorCode),
                httpStatus = status,
                tags = mapOf("error_code" to error.errorCodeName),
            )
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            enhancer?.release()
            enhancer = null
            updateEnhancer(audioSessionId)
        }
    }

    private fun startTicker() {
        tickJob?.cancel()
        tickJob = scope.launch {
            var sinceSave = 0
            while (isActive) {
                delay(1000)
                sinceSave++
                if (sinceSave >= SAVE_EVERY_SEC) {
                    sinceSave = 0
                    saveCurrent(playing = true)
                }
                checkOutroSkip()
            }
        }
    }

    private suspend fun checkOutroSkip() {
        val id = currentEpisodeId.value ?: return
        val outro = container.mediaItems.podcastSettingsFor(id)?.skipOutroSec ?: 0
        if (outro <= 0) return
        val d = exo.duration
        if (d == C.TIME_UNSET || d <= 0) return
        if (exo.currentPosition >= d - outro * 1000L) handleEnded()
    }

    private fun saveCurrent(playing: Boolean) {
        val id = currentEpisodeId.value ?: return
        // Already marked played; saving its position would flip it back to in progress.
        if (endedHandledFor == id) return
        save(id, exo.currentPosition, exo.duration, playing)
    }

    /** Saves the episode that is about to be replaced. */
    private fun saveOutgoing() {
        if (!::exo.isInitialized) return
        val id = exo.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        if (endedHandledFor == id) return
        save(id, exo.currentPosition, exo.duration, playing = false)
    }

    private fun save(id: Long, positionMs: Long, durationMs: Long, playing: Boolean) {
        val threshold = settings.playedThresholdSec * 1000L
        val known = durationMs != C.TIME_UNSET && durationMs > 0
        container.appScope.launch {
            withContext(NonCancellable) {
                val dao = container.db.episodeDao()
                if (known) dao.fillDuration(id, durationMs / 1000)
                if (!playing && known && durationMs - positionMs <= threshold) {
                    container.podcasts.markPlayed(listOf(id))
                } else if (positionMs > 0) {
                    dao.updateProgress(id, positionMs, PlayedState.IN_PROGRESS, System.currentTimeMillis())
                    // Only stops are synced; the 10 s saves during playback would flood the server.
                    if (!playing) container.syncRecorder.progress(id, positionMs, durationMs.takeIf { known })
                }
            }
        }
    }

    /**
     * Marks the current episode played and moves on to Up Next. [byUser] is the user marking it
     * played (the player's "Played" button, a swipe, a menu): the next episode only starts playing
     * if this one was. Marking played an episode already held at its end (sleep timer, or Up Next
     * not autoplaying) moves on anyway. With Up Next empty the player is cleared.
     */
    private fun handleEnded(byUser: Boolean = false) {
        val id = currentEpisodeId.value ?: return
        val again = endedHandledFor == id
        if (again && !(byUser && heldAtEnd == id)) return
        heldAtEnd = null
        endedHandledFor = id
        tickJob?.cancel()
        val keepPlaying = !byUser || exo.playWhenReady
        scope.launch {
            if (!again) container.podcasts.markPlayed(listOf(id))
            val hold = !again && (container.sleepTimer.consumeEndOfEpisode() || !settings.autoPlayQueue)
            val next = if (hold) null else container.queue.pop()
            when {
                next != null && loadAndPlay(next, keepPlaying) -> Unit
                hold -> {
                    exo.pause()
                    if (byUser) {
                        exo.seekTo(0)
                        // Back to the start to be played again: skip its ads again.
                        container.adSkipper.load(id)
                    }
                    heldAtEnd = id
                }
                else -> clearPlayer()
            }
        }
    }

    /** Returns false when [episodeId] can't be played, leaving the player as it was. */
    private suspend fun loadAndPlay(episodeId: Long, play: Boolean = true): Boolean {
        val item = container.mediaItems.build(episodeId) ?: return false
        val start = container.mediaItems.startPosition(episodeId)
        // Bypass the forwarding hook: the outgoing episode was already handled.
        exo.setMediaItem(item, start)
        exo.prepare()
        if (play) exo.play()
        return true
    }

    /** End of Up Next: unload everything so the mini player goes away and nothing resumes it. */
    private suspend fun clearPlayer() {
        exo.stop()
        exo.clearMediaItems()
        currentEpisodeId.value = null
        container.settings.update { it.copy(lastEpisodeId = null) }
    }

    // ---- Stream, then switch to the download ----

    /**
     * When an episode starts streaming, downloads it alongside and swaps the
     * finished file in at the same position, so the rest plays from disk.
     */
    private fun watchForDownload(item: MediaItem?) {
        handoffJob?.cancel()
        handoffJob = null
        val id = item?.mediaId?.toLongOrNull()
        if (id != streamOnlyFor) streamOnlyFor = null
        if (id == null) return
        if (!MediaItemFactory.isStream(item)) {
            watchForDeletion(id)
            return
        }
        // Its download was just deleted; don't fetch it again.
        if (id == streamOnlyFor) return
        handoffJob = scope.launch {
            try {
                container.downloads.enqueue(listOf(id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Streaming carries on without a download.
                ErrorReports.handled(e, "stream_download", url = item.localConfiguration?.uri?.toString())
                return@launch
            }
            container.db.downloadDao().observe(id)
                .first { it != null && it.status == DownloadStatus.DONE && it.localPath != null }
            switchToDownload(id)
        }
    }

    /**
     * The loaded download can be deleted under the player: auto-delete when it's marked played,
     * or the user deleting it. Switch to the stream then, so pressing play (or the
     * player re-reading the file) doesn't fail on a missing file.
     */
    private fun watchForDeletion(episodeId: Long) {
        handoffJob = scope.launch {
            container.db.downloadDao().observe(episodeId).first { d ->
                val path = d?.localPath
                d?.status != DownloadStatus.DONE || path == null || !File(path).exists()
            }
            switchToStream(episodeId)
        }
    }

    private suspend fun switchToStream(episodeId: Long) {
        val current = exo.currentMediaItem
        if (current?.mediaId != episodeId.toString() || MediaItemFactory.isStream(current)) return
        // build() prefers the download, so this is the stream unless the file came back.
        val stream = container.mediaItems.build(episodeId) ?: return
        if (!MediaItemFactory.isStream(stream)) return

        // Finished episodes (marked played, or ended with nothing up next) start over.
        val finished = exo.playbackState == Player.STATE_ENDED || endedHandledFor == episodeId
        val position = if (finished) 0L else exo.currentPosition
        if (!finished) save(episodeId, position, exo.duration, playing = true)
        Sentry.addBreadcrumb("Download of the loaded episode deleted; switching to the stream", "playback")
        handingOff = true
        streamOnlyFor = episodeId
        exo.setMediaItem(stream, position)
        exo.prepare()
        // The transition clears this; keep it so the played episode isn't saved back to in progress.
        if (finished) endedHandledFor = episodeId
    }

    private suspend fun switchToDownload(episodeId: Long) {
        val local = container.mediaItems.buildLocal(episodeId) ?: return
        val current = exo.currentMediaItem
        // Moved on, already local, or finished while downloading.
        if (current?.mediaId != episodeId.toString() || !MediaItemFactory.isStream(current)) return
        if (exo.playbackState == Player.STATE_ENDED || endedHandledFor == episodeId) return

        val position = exo.currentPosition
        // Keep the position safe without marking played or syncing a "stop".
        save(episodeId, position, exo.duration, playing = true)
        Sentry.addBreadcrumb("Switching episode from stream to download", "playback")
        handingOff = true
        // Straight to ExoPlayer: same episode, so skip the outgoing-episode hook.
        // playWhenReady is untouched, so a paused episode stays paused. A stream that
        // had failed recovers here too.
        exo.setMediaItem(local, position)
        exo.prepare()
    }

    private fun beginStart(item: MediaItem) {
        startMonitor.begin(
            name = if (handingOff) PlaybackStartMonitor.HANDOFF else PlaybackStartMonitor.START,
            source = if (MediaItemFactory.isStream(item)) "stream" else "download",
            host = ErrorReports.hostOf(item.localConfiguration?.uri?.toString()),
        )
    }

    /** Asked to play, but nothing started and no error came: tell the user and Sentry. */
    private fun onStall(source: String, host: String?) {
        ErrorReports.handled(
            PlaybackStallException(
                "Playback didn't start within ${PlaybackStartMonitor.STALL_TIMEOUT_MS / 1000} s " +
                    "(state ${exo.playbackState}, loading ${exo.isLoading})",
            ),
            "playback",
            network = false,
            tags = buildMap {
                put("source", source)
                put("stall", "true")
                host?.let { put("host", it) }
            },
        )
        container.player.showError(PlaybackErrors.STALLED)
    }

    // ---- Session callback ----

    private inner class SessionCallback : MediaSession.Callback {
        /** Controllers send bare media ids; resolve them to playable items. */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            mediaItems.mapNotNull { item ->
                val built = item.mediaId.toLongOrNull()?.let { container.mediaItems.build(it) }
                if (built == null) {
                    // Otherwise the play request silently does nothing.
                    ErrorReports.handled(IllegalStateException("No playable episode for media id"), "playback")
                    container.player.showError(PlaybackErrors.NOT_FOUND)
                }
                built
            }.toMutableList()
        }

        /** Bluetooth/"resume" from the system: restore the last episode. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val id = container.settings.current().lastEpisodeId
                ?: throw UnsupportedOperationException("Nothing to resume")
            val item = container.mediaItems.build(id) ?: throw UnsupportedOperationException("Episode gone")
            MediaSession.MediaItemsWithStartPosition(
                listOf(item),
                0,
                container.mediaItems.startPosition(id),
            )
        }
    }

    private companion object {
        const val SAVE_EVERY_SEC = 10
        const val AD_POLL_MS = 250L
        const val BOOST_GAIN_MB = 600 // +6 dB
    }
}
