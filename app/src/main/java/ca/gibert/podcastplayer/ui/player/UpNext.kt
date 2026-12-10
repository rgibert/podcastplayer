package ca.gibert.podcastplayer.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast
import ca.gibert.podcastplayer.data.feed.Durations
import ca.gibert.podcastplayer.ui.common.Artwork
import ca.gibert.podcastplayer.ui.common.EmptyState
import ca.gibert.podcastplayer.ui.common.LocalContainer
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Up Next: drag to reorder, swipe to remove, clear all. */
@Composable
fun UpNextList(onOpenEpisode: (Long) -> Unit, modifier: Modifier = Modifier) {
    val c = LocalContainer.current
    val queue by c.queue.queue.collectAsStateWithLifecycle(emptyList())
    var order by remember { mutableStateOf(queue) }
    var dragging by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(queue) { if (!dragging) order = queue }

    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        order = order.toMutableList().apply { add(to.index, removeAt(from.index)) }
    }

    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val totalSec = order.sumOf { it.episode.durationSec ?: 0L }
            Text(
                "${order.size} episodes" + if (totalSec > 0) " · ${Durations.formatShort(totalSec)}" else "",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            if (order.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text("Clear") }
        }
        if (order.isEmpty()) {
            EmptyState("Up Next is empty", "Add episodes with “Play next” or “Play last”, or by swiping in any list.")
        } else {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                items(order, key = { it.episode.id }) { item ->
                    ReorderableItem(reorderState, key = item.episode.id) { isDragging ->
                        val dismiss = rememberSwipeToDismissBoxState(
                            confirmValueChange = { v ->
                                if (v != SwipeToDismissBoxValue.Settled) c.actions.removeFromQueue(item.episode.id)
                                v != SwipeToDismissBoxValue.Settled
                            },
                        )
                        // Only a leftward swipe removes: a rightward one is how you move
                        // back to the Details tab, and must not delete an episode.
                        SwipeToDismissBox(
                            state = dismiss,
                            enableDismissFromStartToEnd = false,
                            backgroundContent = {
                                Box(
                                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 24.dp),
                                    contentAlignment = Alignment.CenterEnd,
                                ) { Text("Remove", color = MaterialTheme.colorScheme.onErrorContainer) }
                            },
                        ) {
                            QueueRow(
                                item = item,
                                elevated = isDragging,
                                onClick = { onOpenEpisode(item.episode.id) },
                                handle = {
                                    IconButton(
                                        onClick = {},
                                        modifier = Modifier.draggableHandle(
                                            onDragStarted = { dragging = true },
                                            onDragStopped = {
                                                dragging = false
                                                val ids = order.map { it.episode.id }
                                                c.appScope.launch { c.queue.reorder(ids) }
                                            },
                                        ),
                                    ) { Icon(Icons.Filled.DragHandle, contentDescription = "Reorder") }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear Up Next?") },
            text = { Text("All ${order.size} episodes will be removed from the queue.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    c.appScope.launch { c.queue.clear() }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun QueueRow(
    item: EpisodeWithPodcast,
    elevated: Boolean,
    onClick: () -> Unit,
    handle: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (elevated) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(item.artworkUrl, 48.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.episode.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                item.podcast.title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        handle()
    }
}
