package ca.gibert.podcastplayer.ui.podcast

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.resolve
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.ui.settings.adSkipLabel
import ca.gibert.podcastplayer.data.db.AutoAddMode
import ca.gibert.podcastplayer.data.db.EpisodeSort
import ca.gibert.podcastplayer.data.db.PodcastEntity
import ca.gibert.podcastplayer.data.db.PodcastSettingsEntity
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.ui.common.Artwork
import ca.gibert.podcastplayer.ui.common.EpisodeList
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import ca.gibert.podcastplayer.ui.common.rememberArtworkColor
import ca.gibert.podcastplayer.ui.player.EffectsEditor
import ca.gibert.podcastplayer.ui.podcasts.MoveToFolderDialog
import ca.gibert.podcastplayer.ui.settings.ChoiceRow
import ca.gibert.podcastplayer.ui.settings.ClickRow
import ca.gibert.podcastplayer.ui.settings.SectionTitle
import ca.gibert.podcastplayer.ui.settings.SwitchRow
import ca.gibert.podcastplayer.ui.youtube.YouTubeChannelDialog
import ca.gibert.podcastplayer.ui.youtube.message
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastDetailScreen(
    podcastId: Long,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onOpenEpisode: (Long) -> Unit,
    onNewFolder: (podcastId: Long) -> Unit,
) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val podcast by remember(podcastId) { c.podcasts.podcast(podcastId) }.collectAsStateWithLifecycle(null)
    val episodes by remember(podcastId) { c.podcasts.episodesFor(podcastId) }.collectAsStateWithLifecycle(emptyList())
    val settings by remember(podcastId) { c.podcasts.podcastSettings(podcastId) }
        .collectAsStateWithLifecycle(PodcastSettingsEntity(podcastId))
    var refreshing by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmUnsubscribe by remember { mutableStateOf(false) }
    var confirmArchiveAll by remember { mutableStateOf(false) }
    var showFolders by remember { mutableStateOf(false) }
    var editAutoArchive by remember { mutableStateOf(false) }
    var editYouTube by remember { mutableStateOf(false) }
    // Persisted per podcast so the choice survives leaving the screen.
    val showArchived = settings.showArchived
    fun setShowArchived(show: Boolean) {
        scope.launch { c.podcasts.updateSettings(settings.copy(showArchived = show)) }
    }

    val visible = remember(episodes, showArchived) { episodes.filter { showArchived || !it.episode.archived } }
    val archivedCount = remember(episodes) { episodes.count { it.episode.archived } }

    ScreenScaffold(
        title = podcast?.title ?: "",
        onBack = onBack,
        actions = {
            IconButton(onClick = { showSettings = true }) {
                Icon(Icons.Outlined.Settings, contentDescription = "Podcast settings")
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (showArchived) "Hide archived" else "Show archived") },
                        leadingIcon = {
                            Icon(if (showArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive, contentDescription = null)
                        },
                        enabled = archivedCount > 0 || showArchived,
                        onClick = {
                            menu = false
                            setShowArchived(!showArchived)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Mark all played") },
                        onClick = {
                            menu = false
                            c.actions.markPlayed(episodes.map { it.episode.id })
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Archive all") },
                        leadingIcon = { Icon(Icons.Outlined.Archive, contentDescription = null) },
                        enabled = archivedCount < episodes.size,
                        onClick = {
                            menu = false
                            confirmArchiveAll = true
                        },
                    )
                    podcast?.website?.let { site ->
                        DropdownMenuItem(
                            text = { Text("Open website") },
                            onClick = {
                                menu = false
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(site))) }
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Move to folder…") },
                        onClick = {
                            menu = false
                            showFolders = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Unsubscribe") },
                        onClick = {
                            menu = false
                            confirmUnsubscribe = true
                        },
                    )
                }
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    runCatching { c.podcasts.refresh(podcastId) }
                        .onFailure {
                            ErrorReports.handled(
                                it,
                                "feed_refresh",
                                url = podcast?.feedUrl,
                                tags = mapOf("trigger" to "manual"),
                            )
                            snackbar.showSnackbar("Couldn't refresh: ${it.message}")
                        }
                    refreshing = false
                    if (settings.youtubeChannelId != null) {
                        c.appScope.launch {
                            try {
                                c.youtube.matchChannel(podcastId, deep = false)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                c.youtube.report(e, "match")
                            }
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            EpisodeList(
                episodes = visible,
                onOpen = onOpenEpisode,
                showArtwork = false,
                header = {
                    item(key = "header") { podcast?.let { PodcastHeader(it, episodes.size) } }
                    if (archivedCount > 0) {
                        item(key = "archived-toggle") {
                            ArchivedToggleRow(archivedCount, showArchived) { setShowArchived(!showArchived) }
                        }
                    }
                    if (visible.isEmpty() && archivedCount > 0) {
                        item(key = "all-archived") {
                            Text(
                                "All episodes are archived",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                            )
                        }
                    }
                },
            )
        }
    }

    if (showSettings) {
        ModalBottomSheet(onDismissRequest = { showSettings = false }) {
            PodcastSettingsSheet(
                settings,
                onEditAutoArchive = { editAutoArchive = true },
                onEditYouTube = { editYouTube = true },
            ) { updated ->
                val before = settings.adSkipMode
                scope.launch {
                    c.podcasts.updateSettings(updated)
                    if (updated.adSkipMode != before) c.adSkipRepository.onModeChanged(podcastId)
                }
            }
        }
    }

    if (editYouTube) {
        YouTubeChannelDialog(
            currentId = settings.youtubeChannelId,
            currentTitle = settings.youtubeChannelTitle,
            hasApiKey = c.youtube.hasApiKey,
            onDismiss = { editYouTube = false },
            onSave = { input -> c.youtube.setChannel(podcastId, input) },
            onDone = { result ->
                editYouTube = false
                result.message()?.let { scope.launch { snackbar.showSnackbar(it) } }
            },
        )
    }

    if (editAutoArchive) {
        val titles = remember(episodes) { episodes.filter { !it.episode.archived }.map { it.episode.title } }
        AutoArchiveDialog(
            initial = settings.autoArchiveRegex,
            titles = titles,
            onDismiss = { editAutoArchive = false },
            onSave = { pattern, archiveExisting ->
                editAutoArchive = false
                scope.launch {
                    c.podcasts.updateSettings(settings.copy(autoArchiveRegex = pattern))
                    if (archiveExisting) {
                        val n = c.podcasts.archiveMatching(podcastId, pattern)
                        if (n > 0) snackbar.showSnackbar("Archived $n episode${if (n == 1) "" else "s"}")
                    }
                }
            },
        )
    }

    if (showFolders) {
        MoveToFolderDialog(
            podcastId = podcastId,
            onDismiss = { showFolders = false },
            onNewFolder = {
                showFolders = false
                onNewFolder(podcastId)
            },
        )
    }

    if (confirmArchiveAll) {
        AlertDialog(
            onDismissRequest = { confirmArchiveAll = false },
            title = { Text("Archive all episodes?") },
            text = { Text("Archived episodes are removed from the queue and their downloads are deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmArchiveAll = false
                    c.actions.archive(episodes.filter { !it.episode.archived }.map { it.episode.id })
                }) { Text("Archive all") }
            },
            dismissButton = { TextButton(onClick = { confirmArchiveAll = false }) { Text("Cancel") } },
        )
    }

    if (confirmUnsubscribe) {
        AlertDialog(
            onDismissRequest = { confirmUnsubscribe = false },
            title = { Text("Unsubscribe?") },
            text = { Text("This removes the podcast, its episodes and any downloaded files.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnsubscribe = false
                    scope.launch {
                        c.podcasts.unsubscribe(podcastId)
                        onBack()
                    }
                }) { Text("Unsubscribe") }
            },
            dismissButton = { TextButton(onClick = { confirmUnsubscribe = false }) { Text("Cancel") } },
        )
    }
}

/** Sits just under the header so the toggle is reachable without scrolling the whole list. */
@Composable
private fun ArchivedToggleRow(archivedCount: Int, showArchived: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$archivedCount archived",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onToggle) { Text(if (showArchived) "Hide archived" else "Show archived") }
    }
    HorizontalDivider()
}

@Composable
private fun PodcastHeader(podcast: PodcastEntity, episodeCount: Int) {
    val tint = rememberArtworkColor(podcast.artworkUrl)
    var expanded by remember { mutableStateOf(false) }
    val description = remember(podcast.description) {
        podcast.description?.let { HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim() }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(tint, MaterialTheme.colorScheme.background)))
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Artwork(podcast.artworkUrl, 160.dp, corner = 12.dp)
        Spacer(Modifier.height(12.dp))
        Text(podcast.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        podcast.author?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            "$episodeCount episodes",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!description.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.animateContentSize().clickable { expanded = !expanded },
            )
        }
    }
    HorizontalDivider()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PodcastSettingsSheet(
    s: PodcastSettingsEntity,
    onEditAutoArchive: () -> Unit,
    onEditYouTube: () -> Unit,
    onChange: (PodcastSettingsEntity) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        SectionTitle("Playback effects")
        SwitchRow("Custom effects for this podcast", s.effectsOverride, "Otherwise the global effects apply") {
            onChange(s.copy(effectsOverride = it))
        }
        if (s.effectsOverride) {
            EffectsEditor(
                speed = s.speed,
                trimSilence = s.trimSilence,
                volumeBoost = s.volumeBoost,
                onSpeed = { onChange(s.copy(speed = it)) },
                onTrim = { onChange(s.copy(trimSilence = it)) },
                onBoost = { onChange(s.copy(volumeBoost = it)) },
            )
        }
        ChoiceRow(
            "Skip first",
            s.skipIntroSec,
            listOf(0, 5, 10, 15, 20, 30, 45, 60, 90, 120),
            label = { if (it == 0) "Off" else "${it}s" },
        ) { onChange(s.copy(skipIntroSec = it)) }
        ChoiceRow(
            "Skip last",
            s.skipOutroSec,
            listOf(0, 5, 10, 15, 20, 30, 45, 60, 90, 120),
            label = { if (it == 0) "Off" else "${it}s" },
        ) { onChange(s.copy(skipOutroSec = it)) }

        SectionTitle("Commercials")
        val global by LocalContainer.current.settings.settings
            .collectAsStateWithLifecycle(AppSettings())
        ChoiceRow(
            "Skip ads",
            s.adSkipMode,
            AdSkipMode.entries,
            label = { adSkipLabel(it, global.adSkipMode) },
        ) { onChange(s.copy(adSkipMode = it)) }
        if (s.adSkipMode.resolve(global.adSkipMode) != AdSkipMode.OFF) {
            Text(
                "Ads are found from the show's chapters, and from audio that repeats across downloaded " +
                    "episodes once two or more are downloaded. Skip forward also jumps to the end of an ad.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        SectionTitle("New episodes")
        SwitchRow("Auto-download", s.autoDownload, "Uses the Wi-Fi and charging rules in Profile") {
            onChange(s.copy(autoDownload = it))
        }
        ChoiceRow(
            "Add to Up Next",
            s.autoAddToQueue,
            AutoAddMode.entries,
            label = {
                when (it) {
                    AutoAddMode.OFF -> "Off"
                    AutoAddMode.TOP -> "Top"
                    AutoAddMode.BOTTOM -> "Bottom"
                }
            },
        ) { onChange(s.copy(autoAddToQueue = it)) }
        SwitchRow("Notifications", s.notifyNewEpisodes) { onChange(s.copy(notifyNewEpisodes = it)) }
        ClickRow(
            "Auto-archive titles matching",
            subtitle = s.autoArchiveRegex?.takeIf { it.isNotBlank() } ?: "Off",
            onClick = onEditAutoArchive,
        )

        SectionTitle("YouTube")
        ClickRow(
            "YouTube channel",
            subtitle = s.youtubeChannelTitle?.takeIf { it.isNotBlank() }
                ?: s.youtubeChannelId
                ?: "Off. Set it to link episodes to their videos and comments",
            onClick = onEditYouTube,
        )

        SectionTitle("Episode order")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            EpisodeSort.entries.forEachIndexed { i, sort ->
                SegmentedButton(
                    selected = s.episodeSort == sort,
                    onClick = { onChange(s.copy(episodeSort = sort)) },
                    shape = SegmentedButtonDefaults.itemShape(i, EpisodeSort.entries.size),
                ) { Text(if (sort == EpisodeSort.NEWEST_FIRST) "Newest first" else "Oldest first") }
            }
        }
        Spacer(Modifier.width(1.dp))
    }
}
