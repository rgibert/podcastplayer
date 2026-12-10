package ca.gibert.podcastplayer.ui.podcasts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.data.db.PodcastWithCounts
import ca.gibert.podcastplayer.data.repo.Library
import ca.gibert.podcastplayer.data.repo.LibraryItem
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.data.settings.LibraryGridSize
import ca.gibert.podcastplayer.data.settings.LibrarySort
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.ui.common.Artwork
import ca.gibert.podcastplayer.ui.common.EmptyState
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastsScreen(
    snackbar: SnackbarHostState,
    onOpenPodcast: (Long) -> Unit,
    onOpenFolder: (Long) -> Unit,
    onNewFolder: () -> Unit,
    onDiscover: () -> Unit,
) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val library by c.podcasts.library.collectAsStateWithLifecycle(null)
    val folders by c.folders.all.collectAsStateWithLifecycle(null)
    val order by c.folders.order.collectAsStateWithLifecycle(emptyMap())
    val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    var refreshing by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }

    val tiles = remember(library, folders, settings.librarySort, order) {
        Library.build(library.orEmpty(), folders.orEmpty(), settings.librarySort, order)
    }
    val shown = rememberTileOrder(tiles) { it.key }
    val haptics = LocalHapticFeedback.current
    val gridState = rememberLazyGridState()
    val reorderState = rememberReorderableLazyGridState(gridState) { from, to ->
        shown.move(from.index, to.index)
    }

    fun save() {
        val switched = saveTileOrder(c, shown.settle(), settings.librarySort) { Library.positionsOf(tiles) }
        if (switched) scope.launch { snackbar.showSnackbar("Library sorted by custom order") }
    }

    ScreenScaffold(
        title = "Podcasts",
        actions = {
            IconButton(onClick = onNewFolder) {
                Icon(Icons.Outlined.CreateNewFolder, contentDescription = "New folder")
            }
            Box {
                IconButton(onClick = { sortMenu = true }) {
                    Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort and grid size")
                }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    listOf(
                        LibrarySort.LATEST_EPISODE to "Latest episode",
                        LibrarySort.NAME to "Name",
                        LibrarySort.DATE_ADDED to "Date added",
                        LibrarySort.MANUAL to "Custom (hold and drag)",
                    ).forEach { (sort, label) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            trailingIcon = {
                                if (settings.librarySort == sort) Icon(Icons.Filled.Check, contentDescription = "Selected")
                            },
                            onClick = {
                                sortMenu = false
                                scope.launch { c.settings.update { it.copy(librarySort = sort) } }
                            },
                        )
                    }
                    HorizontalDivider()
                    Text(
                        "Grid size",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                    LibraryGridSize.entries.forEach { size ->
                        DropdownMenuItem(
                            text = { Text(size.label) },
                            trailingIcon = {
                                if (settings.libraryGridSize == size) Icon(Icons.Filled.Check, contentDescription = "Selected")
                            },
                            onClick = {
                                sortMenu = false
                                scope.launch { c.settings.update { it.copy(libraryGridSize = size) } }
                            },
                        )
                    }
                }
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    val result = runCatching { c.podcasts.refreshAll(notify = false) }
                    refreshing = false
                    c.appScope.launch { c.youtube.matchAllChannels() }
                    result.onSuccess {
                        if (it.newEpisodes > 0) snackbar.showSnackbar("${it.newEpisodes} new episodes")
                        if (it.failed > 0) snackbar.showSnackbar("${it.failed} feeds couldn't be refreshed")
                    }.onFailure {
                        ErrorReports.handled(it, "refresh_all", tags = mapOf("trigger" to "manual"))
                        snackbar.showSnackbar("Refresh failed: ${it.message}")
                    }
                }
            },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            when {
                library == null || folders == null -> Unit
                tiles.isEmpty() -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                    EmptyState(
                        title = "No podcasts yet",
                        message = "Find shows in Discover, add a feed URL, or import an OPML file from Profile.",
                    ) {
                        Button(onClick = onDiscover) { Text("Discover podcasts") }
                    }
                }
                else -> LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(settings.libraryGridSize.minTile),
                    contentPadding = PaddingValues(settings.libraryGridSize.spacing + 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(settings.libraryGridSize.spacing),
                    verticalArrangement = Arrangement.spacedBy(settings.libraryGridSize.spacing),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(shown.tiles, key = { _, it -> it.key }) { index, item ->
                        ReorderableItem(reorderState, key = item.key) { isDragging ->
                            val tileModifier = Modifier
                                .dragLift(isDragging)
                                .longPressDraggableHandle(
                                    onDragStarted = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        shown.dragging = true
                                    },
                                    onDragStopped = { save() },
                                )
                                .moveActions(index, shown.tiles.size) { to ->
                                    shown.move(index, to)
                                    save()
                                }
                            when (item) {
                                is LibraryItem.Show -> PodcastTile(
                                    item.podcast,
                                    settings.libraryGridSize,
                                    onClick = { onOpenPodcast(item.podcast.podcast.id) },
                                    modifier = tileModifier,
                                )
                                is LibraryItem.Folder -> FolderTile(
                                    item,
                                    settings.libraryGridSize,
                                    onClick = { onOpenFolder(item.folder.id) },
                                    modifier = tileModifier,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PodcastTile(
    p: PodcastWithCounts,
    size: LibraryGridSize,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "${p.podcast.title}, ${p.unplayedCount} unplayed"
            },
    ) {
        BoxWithArtwork(p)
        if (p.unplayedCount > 0) {
            Badge(
                containerColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(if (size == LibraryGridSize.SMALL) 2.dp else 4.dp),
            ) {
                Text(if (p.unplayedCount > 99) "99+" else p.unplayedCount.toString())
            }
        }
    }
}

@Composable
private fun BoxWithArtwork(p: PodcastWithCounts) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Artwork(p.podcast.artworkUrl, maxWidth, corner = 6.dp)
    }
}

/** Minimum tile width; the grid fits as many columns as this allows. */
internal val LibraryGridSize.minTile: Dp
    get() = when (this) {
        LibraryGridSize.SMALL -> 72.dp
        LibraryGridSize.MEDIUM -> 88.dp
        LibraryGridSize.LARGE -> 104.dp
    }

internal val LibraryGridSize.spacing: Dp
    get() = when (this) {
        LibraryGridSize.SMALL -> 6.dp
        LibraryGridSize.MEDIUM -> 8.dp
        LibraryGridSize.LARGE -> 10.dp
    }

val LibraryGridSize.label: String
    get() = when (this) {
        LibraryGridSize.SMALL -> "Small"
        LibraryGridSize.MEDIUM -> "Medium"
        LibraryGridSize.LARGE -> "Large"
    }
