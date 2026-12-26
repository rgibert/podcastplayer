package ca.gibert.podcastplayer.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.EpisodeSegmentEntity
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast
import ca.gibert.podcastplayer.data.db.SegmentSource
import ca.gibert.podcastplayer.data.feed.Durations
import ca.gibert.podcastplayer.data.feed.EpisodeNumbers
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.playback.PlayerUiState
import ca.gibert.podcastplayer.playback.SleepState
import ca.gibert.podcastplayer.ui.common.Artwork
import ca.gibert.podcastplayer.ui.common.Formats
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.episode.EpisodeAdsSection
import ca.gibert.podcastplayer.ui.episode.ShowNotes
import ca.gibert.podcastplayer.ui.theme.LocalEInk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** The episode the player is on (or last played), joined with its podcast. */
@Composable
fun rememberNowPlaying(): Pair<PlayerUiState, EpisodeWithPodcast?> {
    val c = LocalContainer.current
    val state by c.player.state.collectAsStateWithLifecycle()
    val episode by remember(state.episodeId) {
        state.episodeId?.let { c.podcasts.episode(it) } ?: flowOf(null)
    }.collectAsStateWithLifecycle(null)
    return state to episode
}

@Composable
fun MiniPlayer(onExpand: () -> Unit) {
    val c = LocalContainer.current
    val (state, item) = rememberNowPlaying()
    val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    item ?: return
    val progress = when {
        state.durationMs > 0 -> state.positionMs.toFloat() / state.durationMs
        else -> item.episode.durationSec?.takeIf { it > 0 }?.let { item.episode.positionMs / 1000f / it } ?: 0f
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp) {
        Column {
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                drawStopIndicator = {},
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = "Open player", onClick = onExpand)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(item.artworkUrl, 44.dp, corner = 6.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.episode.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        item.podcast.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val ad by c.adSkipper.active.collectAsStateWithLifecycle()
                if (ad?.episodeId == item.episode.id) {
                    TextButton(onClick = { c.adSkipper.skipActive() }) { Text("Skip ad") }
                } else {
                    SkipButton("${settings.skipBackSec}", back = true, small = true) { c.player.skipBack() }
                }
                PlayPauseIcon(state, small = true) { c.player.togglePlayPause() }
                SkipButton("${settings.skipForwardSec}", back = false, small = true) { c.player.skipForward() }
            }
        }
    }
}

@Composable
private fun PlayPauseIcon(
    state: PlayerUiState,
    small: Boolean,
    onClick: () -> Unit,
) {
    val size = if (small) 40.dp else 76.dp
    Box(contentAlignment = Alignment.Center) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(size),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            Icon(
                if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (state.isPlaying) "Pause" else "Play",
                modifier = Modifier.size(if (small) 24.dp else 44.dp),
            )
        }
        if (state.isBuffering) CircularProgressIndicator(Modifier.size(size), color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayer(
    onCollapse: () -> Unit,
    onOpenPodcast: (Long) -> Unit,
    onOpenEpisode: (Long) -> Unit,
    onOpenComments: (Long) -> Unit,
) {
    val c = LocalContainer.current
    val (state, item) = rememberNowPlaying()
    val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    val sleep by c.sleepTimer.state.collectAsStateWithLifecycle()
    val podcastSettings by remember(item?.podcast?.id) {
        item?.podcast?.id?.let { c.podcasts.podcastSettings(it) } ?: flowOf(null)
    }.collectAsStateWithLifecycle(null)
    // Tabs are pages of a pager so a horizontal swipe moves between them.
    val pager = rememberPagerState(pageCount = { 2 })
    val scope = rememberCoroutineScope()
    val eink = LocalEInk.current
    val selectTab: (Int) -> Unit = {
        scope.launch { if (eink) pager.scrollToPage(it) else pager.animateScrollToPage(it) }
    }
    var showEffects by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }

    BackHandler(onBack = onCollapse)

    // The overlay sits outside any Surface, so set the content colour explicitly.
    // The background stays plain (light or dark per the theme) rather than taking
    // a tint from the artwork, which made it change colour with every episode.
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                // No bottom inset: the player sits above the app's navigation bar.
                .statusBarsPadding(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCollapse) { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Close player") }
                // The episode's YouTube comments sit where a spacer would balance the close button.
                val commentsFor = item?.episode?.takeIf { c.youtube.hasApiKey && it.youTubeVideo() != null }?.id
                TabRow(
                    selectedTabIndex = pager.currentPage,
                    containerColor = Color.Transparent,
                    modifier = Modifier.weight(1f).padding(end = if (commentsFor == null) 48.dp else 0.dp),
                ) {
                    Tab(selected = pager.currentPage == 0, onClick = { selectTab(0) }, text = { Text("Playing", maxLines = 1) })
                    Tab(selected = pager.currentPage == 1, onClick = { selectTab(1) }, text = { Text("Details", maxLines = 1) })
                }
                if (commentsFor != null) {
                    IconButton(onClick = { onCollapse(); onOpenComments(commentsFor) }) {
                        Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = "YouTube comments")
                    }
                }
            }

            HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) { page ->
                when (page) {
                    0 -> if (item != null) {
                        PlayingPage(
                            state = state,
                            item = item,
                            settings = settings,
                            sleep = sleep,
                            speed = podcastSettings?.takeIf { it.effectsOverride }?.speed ?: settings.effects.speed,
                            onShowEffects = { showEffects = true },
                            onShowSleep = { showSleep = true },
                            onOpenEpisode = { onCollapse(); onOpenEpisode(item.episode.id) },
                            onOpenPodcast = { onCollapse(); onOpenPodcast(item.podcast.id) },
                        )
                    }
                    else -> if (item != null) {
                        PlayerDetails(
                            state = state,
                            item = item,
                            onOpenEpisode = { onCollapse(); onOpenEpisode(item.episode.id) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }

    if (showEffects) {
        ModalBottomSheet(onDismissRequest = { showEffects = false }) { EffectsSheetContent(item?.podcast?.id) }
    }
    if (showSleep) {
        ModalBottomSheet(onDismissRequest = { showSleep = false }) { SleepTimerSheetContent { showSleep = false } }
    }
}

/** The "Playing" tab: artwork, title, scrubber, transport controls and quick actions. */
@Composable
private fun PlayingPage(
    state: PlayerUiState,
    item: EpisodeWithPodcast,
    settings: AppSettings,
    sleep: SleepState,
    speed: Float,
    onShowEffects: () -> Unit,
    onShowSleep: () -> Unit,
    onOpenEpisode: () -> Unit,
    onOpenPodcast: () -> Unit,
) {
    val c = LocalContainer.current
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val side = minOf(maxWidth, maxHeight) - 16.dp
            Artwork(item.artworkUrl, side.coerceAtLeast(120.dp), corner = 16.dp)
        }
        Text(
            item.episode.title,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable(onClick = onOpenEpisode),
        )
        Text(
            item.podcast.title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 4.dp).clickable(onClick = onOpenPodcast),
        )
        Spacer(Modifier.height(16.dp))

        Scrubber(state, item)
        AdSkipBar(item.episode.id)
        MarkAdBar(state, item)

        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SkipButton("${settings.skipBackSec}", back = true) { c.player.skipBack() }
            PlayPauseIcon(state, small = false) { c.player.togglePlayPause() }
            SkipButton("${settings.skipForwardSec}", back = false) { c.player.skipForward() }
        }

        Row(
            Modifier.fillMaxWidth().padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AssistChip(onClick = onShowEffects, label = { Text(formatSpeed(speed)) })
            AssistChip(
                onClick = onShowSleep,
                leadingIcon = { Icon(Icons.Outlined.Bedtime, contentDescription = null, Modifier.size(18.dp)) },
                label = {
                    Text(
                        when (sleep) {
                            is SleepState.Timed -> "On"
                            SleepState.EndOfEpisode -> "End"
                            SleepState.Off -> "Sleep"
                        },
                    )
                },
            )
            AssistChip(
                onClick = { c.actions.markPlayed(listOf(item.episode.id)) },
                leadingIcon = { Icon(Icons.Outlined.CheckCircle, contentDescription = null, Modifier.size(18.dp)) },
                label = { Text("Played") },
            )
        }
    }
}

/**
 * The playing episode's show notes, so chapter timestamps in the description
 * can be tapped to jump straight there, with a compact transport bar below.
 */
@Composable
private fun PlayerDetails(
    state: PlayerUiState,
    item: EpisodeWithPodcast,
    onOpenEpisode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalContainer.current
    val e = item.episode
    val isCurrentLoaded = state.hasMedia && state.episodeId == e.id
    Column(modifier) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Text(
                e.title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.clickable(onClickLabel = "Open episode", onClick = onOpenEpisode),
            )
            Text(
                listOfNotNull(
                    item.podcast.title,
                    EpisodeNumbers.label(e.episodeNumber, e.seasonNumber),
                    Formats.date(e.pubDate),
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            val seek: (Long) -> Unit = { ms ->
                if (isCurrentLoaded) c.player.seekTo(ms) else c.player.play(e.id, startPositionMs = ms)
            }
            // The episode's ads, as on the episode page: tap one to jump there.
            EpisodeAdsSection(item, onSeek = seek)
            Spacer(Modifier.height(12.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            val notes = e.description.orEmpty()
            if (notes.isBlank()) {
                Text(
                    "This episode has no description.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                ShowNotes(html = notes, onSeek = seek)
            }
        }
        HorizontalDivider()
        val duration = when {
            isCurrentLoaded && state.durationMs > 0 -> state.durationMs
            else -> (e.durationSec ?: 0L) * 1000
        }
        val position = if (isCurrentLoaded) state.positionMs else e.positionMs
        // Where playback is, with the episode's ads marked beneath, as on the Playing tab.
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp)) {
            LinearProgressIndicator(
                progress = { if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(3.dp))
            AdMarkers(e.id, duration, inset = 0.dp)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${Durations.format(position / 1000)} / ${Durations.format(duration / 1000)}",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            PlayPauseIcon(state, small = true) { c.player.togglePlayPause() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Scrubber(state: PlayerUiState, item: EpisodeWithPodcast) {
    val c = LocalContainer.current
    val isCurrentLoaded = state.hasMedia && state.episodeId == item.episode.id
    val duration = when {
        isCurrentLoaded && state.durationMs > 0 -> state.durationMs
        else -> (item.episode.durationSec ?: 0L) * 1000
    }
    val position = if (isCurrentLoaded) state.positionMs else item.episode.positionMs
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val shown = if (dragging) dragValue else if (duration > 0) position.toFloat() / duration else 0f

    Slider(
        value = shown.coerceIn(0f, 1f),
        onValueChange = {
            dragging = true
            dragValue = it
        },
        onValueChangeFinished = {
            if (duration > 0) c.player.seekTo((dragValue * duration).toLong())
            dragging = false
        },
        enabled = duration > 0 && isCurrentLoaded,
        modifier = Modifier.fillMaxWidth(),
        // No Material 3 "stop indicator" dot at the end of the track.
        track = { sliderState ->
            SliderDefaults.Track(
                sliderState = sliderState,
                enabled = duration > 0 && isCurrentLoaded,
                drawStopIndicator = null,
            )
        },
    )
    AdMarkers(item.episode.id, duration)
    Row(Modifier.fillMaxWidth()) {
        val posSec = ((if (dragging) (dragValue * duration).toLong() else position) / 1000)
        Text(Durations.format(posSec), style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
        Text(
            "-" + Durations.format(((duration / 1000) - posSec).coerceAtLeast(0)),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/**
 * Ad segments drawn as marks under a timeline; rejected ones aren't shown. [inset] lines
 * the marks up with the track above (the slider's track is inset by half its thumb).
 */
@Composable
private fun AdMarkers(episodeId: Long, durationMs: Long, inset: Dp = 10.dp) {
    val c = LocalContainer.current
    val segments by remember(episodeId) { c.adSkipRepository.segments(episodeId) }
        .collectAsStateWithLifecycle(emptyList())
    val ads = segments.filter { !it.rejected }
    if (durationMs <= 0 || ads.isEmpty()) return
    val color = MaterialTheme.colorScheme.tertiary
    Canvas(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = inset)
            .height(4.dp)
            .semantics { contentDescription = "${ads.size} ads marked on the timeline" },
    ) {
        for (ad in ads) {
            val start = (ad.startMs.toFloat() / durationMs).coerceIn(0f, 1f) * size.width
            val end = (ad.endMs.toFloat() / durationMs).coerceIn(0f, 1f) * size.width
            drawRoundRect(
                color = color,
                topLeft = Offset(start, 0f),
                size = Size((end - start).coerceAtLeast(2f), size.height),
                cornerRadius = CornerRadius(size.height / 2),
            )
        }
    }
}

/** "Skip ad" while an ad plays, or "Skipped … Undo" right after an automatic skip. */
@Composable
private fun AdSkipBar(episodeId: Long) {
    val c = LocalContainer.current
    val active by c.adSkipper.active.collectAsStateWithLifecycle()
    val lastSkip by c.adSkipper.lastSkip.collectAsStateWithLifecycle()
    val skipped = lastSkip?.takeIf { it.episodeId == episodeId }
    val current = active?.takeIf { it.episodeId == episodeId }
    val segment = skipped?.segment ?: current?.segment ?: return
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (skipped != null) {
            Text(
                "Skipped ${Durations.format(skipped.lengthMs / 1000)} ad",
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = { c.adSkipper.undo(skipped) }) { Text("Undo") }
        } else {
            FilledTonalButton(onClick = { c.adSkipper.skipActive() }) {
                Icon(Icons.Filled.FastForward, contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Skip ad")
            }
        }
        TextButton(
            onClick = {
                // Play it: the user wants to hear what was skipped.
                skipped?.let { c.adSkipper.undo(it) }
                c.adSkipper.reject(segment)
            },
        ) { Text("Not an ad") }
    }
}

/**
 * "This is an ad", for an ad that wasn't found, and what the last tap marked, with Undo and
 * Adjust. Only shown when the podcast skips ads, and not while a known ad plays or was just skipped.
 */
@Composable
private fun MarkAdBar(state: PlayerUiState, item: EpisodeWithPodcast) {
    val c = LocalContainer.current
    val episodeId = item.episode.id
    val mode by remember(item.podcast.id) { c.adSkipRepository.modeForPodcastFlow(item.podcast.id) }
        .collectAsStateWithLifecycle(AdSkipMode.OFF)
    val last by c.adMarker.last.collectAsStateWithLifecycle()
    val active by c.adSkipper.active.collectAsStateWithLifecycle()
    val lastSkip by c.adSkipper.lastSkip.collectAsStateWithLifecycle()
    var adjusting by remember(episodeId) { mutableStateOf<EpisodeSegmentEntity?>(null) }
    adjusting?.let { segment ->
        AdjustAdSheet(segment, onSeek = { c.player.seekTo(it) }, onDismiss = { adjusting = null })
    }

    if (mode == AdSkipMode.OFF || !state.hasMedia || state.episodeId != episodeId) return
    if (active?.episodeId == episodeId || lastSkip?.episodeId == episodeId) return
    val marked = last?.takeIf { it.segment.episodeId == episodeId }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (marked != null) {
            val segment = marked.segment
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Marked ${Durations.format((segment.endMs - segment.startMs) / 1000)} ad",
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = { c.adMarker.undo() }) { Text("Undo") }
                if (segment.source == SegmentSource.MANUAL) {
                    TextButton(onClick = { adjusting = segment }) { Text("Adjust") }
                }
            }
        }
        TextButton(
            onClick = { c.adMarker.mark(episodeId, state.positionMs, state.durationMs.takeIf { it > 0 }) },
        ) { Text(if (marked != null) "Still an ad" else "This is an ad") }
    }
}

/** Circular-arrow skip button labelled with the configured interval. */
@Composable
private fun SkipButton(seconds: String, back: Boolean, small: Boolean = false, onClick: () -> Unit) {
    val box = if (small) 40.dp else 64.dp
    Box(
        Modifier
            .size(box)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = if (back) "Skip back $seconds seconds" else "Skip forward $seconds seconds" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.Replay,
            contentDescription = null,
            modifier = Modifier
                .size(if (small) 30.dp else 48.dp)
                .graphicsLayer { if (!back) scaleX = -1f },
        )
        Text(
            seconds,
            style = if (small) MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp) else MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(top = if (small) 3.dp else 5.dp),
        )
    }
}
