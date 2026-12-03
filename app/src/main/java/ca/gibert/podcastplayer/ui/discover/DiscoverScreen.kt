package ca.gibert.podcastplayer.ui.discover

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ca.gibert.podcastplayer.AppContainer
import ca.gibert.podcastplayer.data.remote.PodcastIndexFeed
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.ui.common.Artwork
import ca.gibert.podcastplayer.ui.common.EmptyState
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DiscoverState(
    val query: String = "",
    val loading: Boolean = false,
    val results: List<PodcastIndexFeed> = emptyList(),
    val trending: List<PodcastIndexFeed> = emptyList(),
    val error: String? = null,
    val searchAvailable: Boolean = true,
)

class DiscoverViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(DiscoverState(searchAvailable = c.podcastIndex.isConfigured))
    val state: StateFlow<DiscoverState> = _state.asStateFlow()
    private var searchJob: Job? = null

    init {
        if (c.podcastIndex.isConfigured) {
            viewModelScope.launch {
                runCatching { c.podcastIndex.trending() }
                    .onSuccess { list -> _state.update { it.copy(trending = list) } }
                    .onFailure { ErrorReports.handled(it, "discover_trending") }
            }
        }
    }

    fun onQuery(q: String) {
        _state.update { it.copy(query = q) }
        searchJob?.cancel()
        if (q.isBlank()) {
            _state.update { it.copy(results = emptyList(), loading = false, error = null) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(350) // debounce typing
            search(q)
        }
    }

    fun submit() {
        searchJob?.cancel()
        val q = _state.value.query
        if (q.isNotBlank()) searchJob = viewModelScope.launch { search(q) }
    }

    private suspend fun search(q: String) {
        _state.update { it.copy(loading = true, error = null) }
        try {
            val results = c.podcastIndex.search(q.trim())
            _state.update { it.copy(results = results, loading = false) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ErrorReports.handled(e, "discover_search")
            _state.update { it.copy(loading = false, error = e.message ?: "Search failed") }
        }
    }

    companion object {
        fun factory(c: AppContainer) = viewModelFactory { initializer { DiscoverViewModel(c) } }
    }
}

@Composable
fun DiscoverScreen(onPreview: (feedUrl: String, title: String?) -> Unit) {
    val c = LocalContainer.current
    val vm: DiscoverViewModel = viewModel(factory = DiscoverViewModel.factory(c))
    val state by vm.state.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    var addUrl by rememberSaveable { mutableStateOf(false) }

    ScreenScaffold(
        title = "Discover",
        actions = {
            IconButton(onClick = { addUrl = true }) { Icon(Icons.Outlined.Link, contentDescription = "Add feed by URL") }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = state.query,
                onValueChange = vm::onQuery,
                enabled = state.searchAvailable,
                placeholder = { Text(if (state.searchAvailable) "Search podcasts" else "Search unavailable in this build") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.query.isNotEmpty()) {
                        IconButton(onClick = { vm.onQuery("") }) { Icon(Icons.Filled.Clear, contentDescription = "Clear") }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    vm.submit()
                    focus.clearFocus()
                }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())

            val showingResults = state.query.isNotBlank()
            val list = if (showingResults) state.results else state.trending
            when {
                !state.searchAvailable -> EmptyState(
                    "Search isn't configured",
                    "This build has no Podcast Index API key. You can still add podcasts by feed URL.",
                ) { TextButton(onClick = { addUrl = true }) { Text("Add by URL") } }
                state.error != null -> EmptyState("Search failed", state.error ?: "")
                showingResults && list.isEmpty() && !state.loading -> EmptyState("No results", "Try a different search, or add the feed URL directly.")
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    if (!showingResults && list.isNotEmpty()) {
                        item {
                            Text(
                                "Trending",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }
                    items(list, key = { it.id.toString() + it.url }) { feed ->
                        SearchResultRow(feed) { onPreview(feed.url, feed.title) }
                    }
                }
            }
        }
    }

    if (addUrl) {
        AddFeedDialog(
            onDismiss = { addUrl = false },
            onAdd = { url ->
                addUrl = false
                onPreview(url, null)
            },
        )
    }
}

@Composable
private fun SearchResultRow(feed: PodcastIndexFeed, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(feed.artworkUrl, 56.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(feed.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            feed.displayAuthor?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AddFeedDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add podcast by URL") },
        text = {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                placeholder = { Text("https://example.com/feed.xml") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (url.isNotBlank()) onAdd(url.trim()) }),
            )
        },
        confirmButton = { TextButton(onClick = { onAdd(url.trim()) }, enabled = url.isNotBlank()) { Text("Preview") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
