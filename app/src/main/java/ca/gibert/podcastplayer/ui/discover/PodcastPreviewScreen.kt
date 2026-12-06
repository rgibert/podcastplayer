package ca.gibert.podcastplayer.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ca.gibert.podcastplayer.AppContainer
import ca.gibert.podcastplayer.data.feed.Durations
import ca.gibert.podcastplayer.data.feed.EpisodeNumbers
import ca.gibert.podcastplayer.data.feed.ParsedFeed
import ca.gibert.podcastplayer.data.repo.PodcastRepository
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.ui.common.Artwork
import ca.gibert.podcastplayer.ui.common.EmptyState
import ca.gibert.podcastplayer.ui.common.Formats
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import ca.gibert.podcastplayer.ui.common.rememberArtworkColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PreviewState(
    val feed: ParsedFeed? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val subscribing: Boolean = false,
)

class PreviewViewModel(private val c: AppContainer, val feedUrl: String) : ViewModel() {
    private val _state = MutableStateFlow(PreviewState())
    val state: StateFlow<PreviewState> = _state.asStateFlow()
    val subscribedId = c.podcasts.subscribedIdFor(PodcastRepository.normalizeUrl(feedUrl))

    init {
        viewModelScope.launch {
            try {
                val feed = c.podcasts.preview(feedUrl)
                _state.update { it.copy(feed = feed, loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "feed_preview", url = feedUrl)
                _state.update { it.copy(loading = false, error = e.message ?: "Couldn't load this feed") }
            }
        }
    }

    fun subscribe(onDone: (Long) -> Unit) {
        if (_state.value.subscribing) return
        _state.update { it.copy(subscribing = true) }
        viewModelScope.launch {
            try {
                val id = c.podcasts.subscribe(feedUrl, _state.value.feed?.title)
                onDone(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "subscribe", url = feedUrl)
                _state.update { it.copy(subscribing = false, error = e.message ?: "Couldn't subscribe") }
            }
        }
    }

    companion object {
        fun factory(c: AppContainer, url: String) = viewModelFactory { initializer { PreviewViewModel(c, url) } }
    }
}

@Composable
fun PodcastPreviewScreen(
    feedUrl: String,
    title: String?,
    onBack: () -> Unit,
    onOpenPodcast: (Long) -> Unit,
) {
    val c = LocalContainer.current
    val vm: PreviewViewModel = viewModel(key = feedUrl, factory = PreviewViewModel.factory(c, feedUrl))
    val state by vm.state.collectAsStateWithLifecycle()
    val subscribedId by vm.subscribedId.collectAsStateWithLifecycle(null)

    ScreenScaffold(title = state.feed?.title ?: title.orEmpty(), onBack = onBack) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                state.feed == null -> EmptyState("Couldn't load podcast", state.error ?: "Check the feed URL and try again.")
                else -> {
                    val feed = state.feed!!
                    val tint = rememberArtworkColor(feed.artworkUrl)
                    val description = remember(feed.description) {
                        feed.description?.let { HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim() }
                    }
                    val episodes = remember(feed) { feed.episodes.distinctBy { it.guid }.sortedByDescending { it.pubDate ?: 0L } }
                    LazyColumn(Modifier.fillMaxSize()) {
                        item {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .background(Brush.verticalGradient(listOf(tint, MaterialTheme.colorScheme.background)))
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Artwork(feed.artworkUrl, 180.dp, corner = 12.dp)
                                Spacer(Modifier.height(12.dp))
                                Text(feed.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                                feed.author?.let {
                                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Spacer(Modifier.height(12.dp))
                                val existing = subscribedId
                                if (existing != null) {
                                    OutlinedButton(onClick = { onOpenPodcast(existing) }) { Text("Subscribed · Open") }
                                } else {
                                    Button(onClick = { vm.subscribe(onOpenPodcast) }, enabled = !state.subscribing) {
                                        Text(if (state.subscribing) "Subscribing…" else "Subscribe")
                                    }
                                }
                                state.error?.let {
                                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                }
                                if (!description.isNullOrBlank()) {
                                    Spacer(Modifier.height(12.dp))
                                    Text(description, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        items(episodes, key = { it.guid }) { e ->
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Text(
                                    listOfNotNull(
                                        EpisodeNumbers.label(e.episodeNumber, e.seasonNumber),
                                        e.pubDate?.let(Formats::date),
                                        e.durationSec?.let(Durations::formatShort))
                                        .joinToString("  ·  "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(e.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}
