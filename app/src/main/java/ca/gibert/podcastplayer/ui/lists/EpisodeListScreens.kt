package ca.gibert.podcastplayer.ui.lists

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.ui.common.EmptyState
import ca.gibert.podcastplayer.ui.common.EpisodeList
import ca.gibert.podcastplayer.ui.common.Formats
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewReleasesScreen(snackbar: SnackbarHostState, onBack: () -> Unit, onOpenEpisode: (Long) -> Unit) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val episodes by remember { c.podcasts.newReleases() }.collectAsStateWithLifecycle(null)
    var refreshing by remember { mutableStateOf(false) }
    ScreenScaffold(title = "New Releases", onBack = onBack) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    runCatching { c.podcasts.refreshAll(notify = false) }
                        .onFailure {
                            ErrorReports.handled(it, "refresh_all", tags = mapOf("trigger" to "manual"))
                            snackbar.showSnackbar("Refresh failed: ${it.message}")
                        }
                    refreshing = false
                    c.appScope.launch { c.youtube.matchAllChannels() }
                }
            },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            ListOrEmpty(
                episodes,
                emptyTitle = "You're all caught up",
                emptyMessage = "Unplayed episodes from the last two weeks show up here.",
                onOpenEpisode = onOpenEpisode,
            )
        }
    }
}

@Composable
fun InProgressScreen(onBack: () -> Unit, onOpenEpisode: (Long) -> Unit) {
    val c = LocalContainer.current
    val episodes by c.podcasts.inProgress.collectAsStateWithLifecycle(null)
    ScreenScaffold(title = "In Progress", onBack = onBack) { padding ->
        ListOrEmpty(
            episodes,
            emptyTitle = "Nothing in progress",
            emptyMessage = "Episodes you've started will appear here.",
            onOpenEpisode = onOpenEpisode,
            modifier = Modifier.padding(padding),
        )
    }
}

@Composable
fun DownloadsScreen(onBack: () -> Unit, onOpenEpisode: (Long) -> Unit) {
    val c = LocalContainer.current
    val episodes by c.podcasts.downloaded.collectAsStateWithLifecycle(null)
    val total by c.downloads.totalBytes.collectAsStateWithLifecycle(0L)
    ScreenScaffold(title = "Downloads", onBack = onBack) { padding ->
        Column(Modifier.padding(padding)) {
            if (!episodes.isNullOrEmpty()) {
                Text(
                    "Using ${Formats.bytes(total)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                TextButton(
                    onClick = { c.appScope.launch { c.downloads.deleteAllPlayed() } },
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) { Text("Delete played downloads") }
            }
            ListOrEmpty(
                episodes,
                emptyTitle = "No downloads",
                emptyMessage = "Download episodes to listen offline.",
                onOpenEpisode = onOpenEpisode,
            )
        }
    }
}

@Composable
private fun ListOrEmpty(
    episodes: List<EpisodeWithPodcast>?,
    emptyTitle: String,
    emptyMessage: String,
    onOpenEpisode: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        episodes == null -> Unit
        // A lazy list (not a plain column) so pull-to-refresh still works when empty.
        episodes.isEmpty() -> LazyColumn(modifier.fillMaxSize()) {
            item { EmptyState(emptyTitle, emptyMessage, Modifier.fillMaxWidth().padding(top = 48.dp)) }
        }
        else -> EpisodeList(episodes, onOpen = onOpenEpisode, modifier = modifier.fillMaxSize())
    }
}
