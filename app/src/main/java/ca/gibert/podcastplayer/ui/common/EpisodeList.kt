package ca.gibert.podcastplayer.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PlaylistAddCheck
import androidx.compose.material.icons.outlined.PlaylistRemove
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.VerticalAlignTop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.data.db.DownloadStatus
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.feed.Durations
import ca.gibert.podcastplayer.data.feed.EpisodeNumbers
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.data.settings.SwipeAction
import kotlin.math.abs

/** Shared state every episode list needs: what's playing and what's queued. */
data class EpisodeListContext(
    val playingId: Long?,
    val isPlaying: Boolean,
    val queuedIds: Set<Long>,
    val settings: AppSettings,
)

@Composable
fun rememberEpisodeListContext(): EpisodeListContext {
    val c = LocalContainer.current
    val player by c.player.state.collectAsStateWithLifecycle()
    val queued by c.queue.queuedIds.collectAsStateWithLifecycle(emptyList())
    val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    return EpisodeListContext(player.episodeId, player.isPlaying, queued.toSet(), settings)
}

/**
 * Episode list with swipe actions, long-press multi-select and a selection
 * action bar. [header] renders above the episodes inside the same list.
 */
@Composable
fun EpisodeList(
    episodes: List<EpisodeWithPodcast>,
    onOpen: (Long) -> Unit,
    modifier: Modifier = Modifier,
    showArtwork: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(bottom = 16.dp),
    header: LazyListScope.() -> Unit = {},
    footer: LazyListScope.() -> Unit = {},
) {
    val c = LocalContainer.current
    val ctx = rememberEpisodeListContext()
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<Long>()) }
    // Selection survives bulk actions; episodes an action removed from this
    // list (e.g. marked played) simply drop out of the visible selection.
    val visibleIds = remember(episodes) { episodes.mapTo(HashSet()) { it.episode.id } }
    val selected = selectedIds.filter { it in visibleIds }
    val selectedSet = selected.toSet()
    fun toggle(id: Long) {
        selectedIds = if (id in selectedSet) selected - id else selected + id
    }

    Column(modifier) {
        if (selected.isNotEmpty()) {
            SelectionBar(
                count = selected.size,
                onClose = { selectedIds = emptyList() },
                onAction = { action ->
                    val ids = selected
                    when (action) {
                        BulkAction.PLAY_NEXT -> c.actions.playNext(ids)
                        BulkAction.PLAY_LAST -> c.actions.playLast(ids)
                        BulkAction.DOWNLOAD -> c.actions.download(ids)
                        BulkAction.MARK_PLAYED -> c.actions.markPlayed(ids)
                        BulkAction.MARK_UNPLAYED -> c.actions.markUnplayed(ids)
                    }
                },
            )
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
            header()
            items(episodes, key = { it.episode.id }) { item ->
                val id = item.episode.id
                SwipeableEpisodeRow(
                    item = item,
                    ctx = ctx,
                    showArtwork = showArtwork,
                    selected = id in selectedSet,
                    selectionMode = selected.isNotEmpty(),
                    onClick = {
                        if (selected.isNotEmpty()) {
                            toggle(id)
                        } else {
                            onOpen(id)
                        }
                    },
                    onLongClick = { toggle(id) },
                    onPlayPause = {
                        if (ctx.playingId == id && ctx.isPlaying) c.player.pause() else c.actions.play(id)
                    },
                    onSwipe = { action ->
                        c.actions.swipe(
                            action,
                            id,
                            played = item.episode.playedState == PlayedState.PLAYED,
                            queued = id in ctx.queuedIds,
                        )
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
            footer()
        }
    }
}

private enum class BulkAction(val label: String, val icon: ImageVector) {
    PLAY_NEXT("Play next", Icons.Outlined.VerticalAlignTop),
    PLAY_LAST("Play last", Icons.AutoMirrored.Filled.PlaylistAdd),
    DOWNLOAD("Download", Icons.Outlined.Download),
    MARK_PLAYED("Mark played", Icons.Outlined.CheckCircle),
    MARK_UNPLAYED("Mark unplayed", Icons.Outlined.RadioButtonUnchecked),
}

@Composable
private fun SelectionBar(count: Int, onClose: () -> Unit, onAction: (BulkAction) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Clear selection") }
            Text("$count selected", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            BulkAction.entries.forEach { a ->
                IconButton(onClick = { onAction(a) }) { Icon(a.icon, contentDescription = a.label) }
            }
        }
    }
}

/** Fraction of the row width a swipe must travel before its action fires. */
private const val SWIPE_ACTION_FRACTION = 0.45f

@Composable
private fun SwipeableEpisodeRow(
    item: EpisodeWithPodcast,
    ctx: EpisodeListContext,
    showArtwork: Boolean,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPlayPause: () -> Unit,
    onSwipe: (SwipeAction) -> Unit,
) {
    val startAction = ctx.settings.swipeStartToEnd
    val endAction = ctx.settings.swipeEndToStart
    // The state (and its confirm lambda) is remembered once, so read the
    // latest values through State rather than capturing stale ones.
    val currentStart by rememberUpdatedState(startAction)
    val currentEnd by rememberUpdatedState(endAction)
    val currentOnSwipe by rememberUpdatedState(onSwipe)
    var rowWidth by remember { mutableFloatStateOf(0f) }
    lateinit var state: SwipeToDismissBoxState
    state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            // Material accepts a swipe on a short flick (very low velocity
            // threshold), which made actions easy to trigger by accident
            // while scrolling. Only act if the row was actually dragged
            // far enough, regardless of fling speed.
            val dragged = abs(runCatching { state.requireOffset() }.getOrDefault(0f))
            val farEnough = rowWidth > 0f && dragged >= rowWidth * SWIPE_ACTION_FRACTION
            if (farEnough) {
                when (value) {
                    SwipeToDismissBoxValue.StartToEnd -> currentOnSwipe(currentStart)
                    SwipeToDismissBoxValue.EndToStart -> currentOnSwipe(currentEnd)
                    SwipeToDismissBoxValue.Settled -> Unit
                }
            }
            false // always snap back; the action (if any) has been performed
        },
        positionalThreshold = { totalDistance -> totalDistance * SWIPE_ACTION_FRACTION },
    )
    SwipeToDismissBox(
        state = state,
        modifier = Modifier.onSizeChanged { rowWidth = it.width.toFloat() },
        enableDismissFromStartToEnd = !selectionMode && startAction != SwipeAction.NONE,
        enableDismissFromEndToStart = !selectionMode && endAction != SwipeAction.NONE,
        backgroundContent = {
            val action = when (state.dismissDirection) {
                SwipeToDismissBoxValue.StartToEnd -> startAction
                SwipeToDismissBoxValue.EndToStart -> endAction
                SwipeToDismissBoxValue.Settled -> SwipeAction.NONE
            }
            SwipeBackground(
                action,
                alignEnd = state.dismissDirection == SwipeToDismissBoxValue.EndToStart,
                played = item.episode.playedState == PlayedState.PLAYED,
                queued = item.episode.id in ctx.queuedIds,
            )
        },
    ) {
        EpisodeRow(
            item = item,
            isCurrent = ctx.playingId == item.episode.id,
            isPlaying = ctx.playingId == item.episode.id && ctx.isPlaying,
            isQueued = item.episode.id in ctx.queuedIds,
            showArtwork = showArtwork,
            selected = selected,
            onClick = onClick,
            onLongClick = onLongClick,
            onPlayPause = onPlayPause,
        )
    }
}

@Composable
private fun SwipeBackground(action: SwipeAction, alignEnd: Boolean, played: Boolean, queued: Boolean) {
    val (label, icon, color) = when (action) {
        SwipeAction.PLAY_NEXT ->
            if (queued) Triple("Remove from Up Next", Icons.Outlined.PlaylistRemove, MaterialTheme.colorScheme.errorContainer)
            else Triple("Play next", Icons.Outlined.VerticalAlignTop, MaterialTheme.colorScheme.primaryContainer)
        SwipeAction.PLAY_LAST -> Triple("Play last", Icons.AutoMirrored.Filled.PlaylistAdd, MaterialTheme.colorScheme.primaryContainer)
        SwipeAction.TOGGLE_PLAYED ->
            if (played) Triple("Mark unplayed", Icons.Outlined.RadioButtonUnchecked, MaterialTheme.colorScheme.secondaryContainer)
            else Triple("Mark played", Icons.Outlined.CheckCircle, MaterialTheme.colorScheme.secondaryContainer)
        SwipeAction.DOWNLOAD -> Triple("Download", Icons.Outlined.Download, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f))
        SwipeAction.NONE -> Triple("", null, Color.Transparent)
    }
    Box(
        Modifier.fillMaxSize().background(color).padding(horizontal = 24.dp),
        contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        if (icon != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, contentDescription = null)
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EpisodeRow(
    item: EpisodeWithPodcast,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isQueued: Boolean,
    showArtwork: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPlayPause: () -> Unit,
) {
    val e = item.episode
    val played = e.playedState == PlayedState.PLAYED
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f) else MaterialTheme.colorScheme.background
    Row(
        Modifier
            .fillMaxWidth()
            .background(bg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showArtwork) {
            Artwork(item.artworkUrl, 56.dp, Modifier.alpha(if (played) 0.5f else 1f))
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f).alpha(if (played) 0.55f else 1f)) {
            Text(
                listOfNotNull(
                    EpisodeNumbers.label(e.episodeNumber, e.seasonNumber),
                    Formats.date(e.pubDate),
                    item.podcast.title.uppercase().takeIf { showArtwork },
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                e.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            EpisodeStatusLine(item, isQueued)
        }
        Spacer(Modifier.width(8.dp))
        PlayButton(item, isPlaying, onPlayPause)
    }
}

@Composable
fun EpisodeStatusLine(item: EpisodeWithPodcast, isQueued: Boolean) {
    val e = item.episode
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val dl = item.download
        when {
            item.isDownloaded -> Icon(Icons.Filled.DownloadForOffline, "Downloaded", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
            dl != null && (dl.status == DownloadStatus.RUNNING || dl.status == DownloadStatus.QUEUED) -> {
                val total = dl.totalBytes
                if (total != null && total > 0) {
                    CircularProgressIndicator(
                        progress = { (dl.bytesDownloaded.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                }
            }
            dl?.status == DownloadStatus.FAILED -> Icon(Icons.Outlined.ErrorOutline, "Download failed", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.error)
        }
        if (isQueued) Icon(Icons.Outlined.PlaylistAddCheck, "In Up Next", Modifier.size(14.dp), tint = muted)
        val text = when (e.playedState) {
            PlayedState.PLAYED -> "Played"
            PlayedState.IN_PROGRESS -> e.durationSec?.let { d ->
                Durations.formatShort((d - e.positionMs / 1000).coerceAtLeast(0)) + " left"
            } ?: "In progress"
            PlayedState.UNPLAYED -> e.durationSec?.let(Durations::formatShort) ?: ""
        }
        if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.labelMedium, color = muted)
        if (e.playedState == PlayedState.PLAYED) {
            Icon(Icons.Filled.CheckCircle, null, Modifier.size(14.dp), tint = muted)
        }
    }
    if (e.playedState == PlayedState.IN_PROGRESS) {
        val d = e.durationSec
        if (d != null && d > 0) {
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { (e.positionMs / 1000f / d).coerceIn(0f, 1f) },
                modifier = Modifier.width(96.dp).height(3.dp),
                drawStopIndicator = {},
            )
        }
    }
}

@Composable
private fun PlayButton(item: EpisodeWithPodcast, isPlaying: Boolean, onClick: () -> Unit) {
    val e = item.episode
    val d = e.durationSec
    val progress = if (e.playedState == PlayedState.IN_PROGRESS && d != null && d > 0) {
        (e.positionMs / 1000f / d).coerceIn(0f, 1f)
    } else {
        0f
    }
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(44.dp)) {
        CircularProgressIndicator(
            progress = { progress },
            modifier = Modifier.size(40.dp),
            strokeWidth = 2.dp,
            trackColor = MaterialTheme.colorScheme.outlineVariant,
        )
        IconButton(
            onClick = onClick,
            modifier = Modifier.semantics { contentDescription = if (isPlaying) "Pause" else "Play" },
        ) {
            Icon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
