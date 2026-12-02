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
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.data.db.PodcastWithCounts
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.data.settings.LibrarySort
import ca.gibert.podcastplayer.ui.common.Artwork
import ca.gibert.podcastplayer.ui.common.EmptyState
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastsScreen(
    snackbar: SnackbarHostState,
    onOpenPodcast: (Long) -> Unit,
    onDiscover: () -> Unit,
) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val library by c.podcasts.library.collectAsStateWithLifecycle(null)
    val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    var refreshing by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }

    val sorted = remember(library, settings.librarySort) {
        val list = library.orEmpty()
        when (settings.librarySort) {
            LibrarySort.NAME -> list.sortedBy { it.podcast.title.lowercase().removePrefix("the ") }
            LibrarySort.DATE_ADDED -> list.sortedByDescending { it.podcast.subscribedAt }
            LibrarySort.LATEST_EPISODE -> list.sortedByDescending { it.podcast.latestEpisodeAt ?: 0L }
        }
    }

    ScreenScaffold(
        title = "Podcasts",
        actions = {
            Box {
                IconButton(onClick = { sortMenu = true }) {
                    Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort")
                }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    listOf(
                        LibrarySort.LATEST_EPISODE to "Latest episode",
                        LibrarySort.NAME to "Name",
                        LibrarySort.DATE_ADDED to "Date added",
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
                    result.onSuccess {
                        if (it.newEpisodes > 0) snackbar.showSnackbar("${it.newEpisodes} new episodes")
                        if (it.failed > 0) snackbar.showSnackbar("${it.failed} feeds couldn't be refreshed")
                    }.onFailure { snackbar.showSnackbar("Refresh failed: ${it.message}") }
                }
            },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            when {
                library == null -> Unit
                sorted.isEmpty() -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                    EmptyState(
                        title = "No podcasts yet",
                        message = "Find shows in Discover, add a feed URL, or import an OPML file from Profile.",
                    ) {
                        Button(onClick = onDiscover) { Text("Discover podcasts") }
                    }
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(104.dp),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(sorted, key = { it.podcast.id }) { p ->
                        PodcastTile(p, onClick = { onOpenPodcast(p.podcast.id) })
                    }
                }
            }
        }
    }
}

@Composable
private fun PodcastTile(p: PodcastWithCounts, onClick: () -> Unit) {
    Box(
        Modifier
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
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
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
