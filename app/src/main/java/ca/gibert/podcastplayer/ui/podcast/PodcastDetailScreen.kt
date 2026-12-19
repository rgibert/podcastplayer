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
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.OutlinedTextField
import ca.gibert.podcastplayer.adskip.AdSkipRepository
import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.resolve
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.ui.settings.adSkipLabel
import ca.gibert.podcastplayer.data.db.AutoAddMode
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.db.EpisodeSort
import ca.gibert.podcastplayer.data.db.PodcastEntity
import ca.gibert.podcastplayer.data.db.PodcastSettingsEntity
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.ui.common.Artwork
import ca.gibert.podcastplayer.ui.common.EpisodeList
import ca.gibert.podcastplayer.ui.common.ExternalLinks
import ca.gibert.podcastplayer.ui.common.Formats
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import ca.gibert.podcastplayer.ui.common.rememberArtworkColor
import ca.gibert.podcastplayer.ui.player.EffectsEditor
import ca.gibert.podcastplayer.ui.podcasts.MoveToFolderDialog
import ca.gibert.podcastplayer.ui.settings.ChoiceRow
import ca.gibert.podcastplayer.ui.settings.ClickRow
import ca.gibert.podcastplayer.ui.settings.SectionTitle
import ca.gibert.podcastplayer.ui.settings.SwitchRow
import ca.gibert.podcastplayer.ui.theme.LocalEInk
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
    var confirmMarkAllPlayed by remember { mutableStateOf(false) }
    var confirmDownloadAll by remember { mutableStateOf(false) }
    var showFolders by remember { mutableStateOf(false) }
    var editAutoMarkPlayed by remember { mutableStateOf(false) }
    var editYouTube by remember { mutableStateOf(false) }
    // Persisted per podcast so the choice survives leaving the screen.
    val showPlayed = settings.showPlayed
    fun setShowPlayed(show: Boolean) {
        scope.launch { c.podcasts.updateSettings(settings.copy(showPlayed = show)) }
    }

    val visible = remember(episodes, showPlayed) { episodes.filter { showPlayed || !it.isPlayed() } }
    val playedCount = remember(episodes) { episodes.count { it.isPlayed() } }
    // What's listed: unplayed episodes, plus played ones while "Show played" is on.
    val downloadAll = remember(visible) { DownloadAllPlan.of(visible) }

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
                        text = { Text(if (showPlayed) "Hide played" else "Show played") },
                        leadingIcon = {
                            Icon(if (showPlayed) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, contentDescription = null)
                        },
                        enabled = playedCount > 0 || showPlayed,
                        onClick = {
                            menu = false
                            setShowPlayed(!showPlayed)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Mark all played") },
                        leadingIcon = { Icon(Icons.Outlined.CheckCircle, contentDescription = null) },
                        enabled = playedCount < episodes.size,
                        onClick = {
                            menu = false
                            confirmMarkAllPlayed = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Download all") },
                        leadingIcon = { Icon(Icons.Outlined.Download, contentDescription = null) },
                        enabled = downloadAll.count > 0,
                        onClick = {
                            menu = false
                            confirmDownloadAll = true
                        },
                    )
                    podcast?.website?.takeIf { ExternalLinks.isAllowed(it) }?.let { site ->
                        DropdownMenuItem(
                            text = { Text("Open website") },
                            onClick = {
                                menu = false
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(site.trim()))) }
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
                    if (playedCount > 0) {
                        item(key = "played-toggle") {
                            PlayedToggleRow(playedCount, showPlayed) { setShowPlayed(!showPlayed) }
                        }
                    }
                    if (visible.isEmpty() && playedCount > 0) {
                        item(key = "all-played") {
                            Text(
                                "All episodes are played",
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
                onEditAutoMarkPlayed = { editAutoMarkPlayed = true },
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

    if (editAutoMarkPlayed) {
        val titles = remember(episodes) { episodes.filterNot { it.isPlayed() }.map { it.episode.title } }
        AutoMarkPlayedDialog(
            initial = settings.autoMarkPlayedRegex,
            titles = titles,
            onDismiss = { editAutoMarkPlayed = false },
            onSave = { pattern, markExisting ->
                editAutoMarkPlayed = false
                scope.launch {
                    c.podcasts.updateSettings(settings.copy(autoMarkPlayedRegex = pattern))
                    if (markExisting) {
                        val ids = c.podcasts.unplayedMatching(podcastId, pattern)
                        if (ids.isNotEmpty()) {
                            c.actions.markPlayed(ids)
                            snackbar.showSnackbar("Marked ${ids.size} episode${if (ids.size == 1) "" else "s"} played")
                        }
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

    if (confirmMarkAllPlayed) {
        AlertDialog(
            onDismissRequest = { confirmMarkAllPlayed = false },
            title = { Text("Mark all episodes played?") },
            text = { Text("Played episodes are removed from Up Next and hidden here unless you show them.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmMarkAllPlayed = false
                    c.actions.markPlayed(episodes.filterNot { it.isPlayed() }.map { it.episode.id })
                }) { Text("Mark all played") }
            },
            dismissButton = { TextButton(onClick = { confirmMarkAllPlayed = false }) { Text("Cancel") } },
        )
    }

    if (confirmDownloadAll) {
        // Recomputed while open, so episodes that finish or start downloading meanwhile drop out.
        val plan = downloadAll
        val n = plan.count
        val episodesText = "$n episode${if (n == 1) "" else "s"}"
        val size = when {
            plan.knownBytes <= 0 -> null
            plan.sizeIncomplete -> "at least ${Formats.bytes(plan.knownBytes)}"
            else -> "about ${Formats.bytes(plan.knownBytes)}"
        }
        AlertDialog(
            onDismissRequest = { confirmDownloadAll = false },
            title = { Text("Download $episodesText?") },
            text = {
                Text(
                    buildString {
                        append(if (showPlayed) "Every episode listed here" else "Every unplayed episode")
                        append(" that isn't downloaded yet")
                        if (size != null) append(", $size")
                        append(". Downloads start now and may use mobile data.")
                    },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = n > 0,
                    onClick = {
                        confirmDownloadAll = false
                        c.actions.download(plan.episodeIds)
                        scope.launch { snackbar.showSnackbar("Downloading $episodesText") }
                    },
                ) { Text("Download") }
            },
            dismissButton = { TextButton(onClick = { confirmDownloadAll = false }) { Text("Cancel") } },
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

private fun EpisodeWithPodcast.isPlayed() = episode.playedState == PlayedState.PLAYED

/** Sits just under the header so the toggle is reachable without scrolling the whole list. */
@Composable
private fun PlayedToggleRow(playedCount: Int, showPlayed: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$playedCount played",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onToggle) { Text(if (showPlayed) "Hide played" else "Show played") }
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
                modifier = Modifier
                    .then(if (LocalEInk.current) Modifier else Modifier.animateContentSize())
                    .clickable { expanded = !expanded },
            )
        }
    }
    HorizontalDivider()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PodcastSettingsSheet(
    s: PodcastSettingsEntity,
    onEditAutoMarkPlayed: () -> Unit,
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
            ShortestAdField(s.minAdSec) { onChange(s.copy(minAdSec = it)) }
            Text(
                "Ads are found from the show's chapters, and from audio that repeats across downloaded " +
                    "episodes once two or more are downloaded. Repeats shorter than the shortest ad are " +
                    "treated as part of the show, like a theme or a jingle. Skip forward also jumps to the " +
                    "end of an ad.",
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
            "Auto-mark played titles matching",
            subtitle = s.autoMarkPlayedRegex?.takeIf { it.isNotBlank() } ?: "Off",
            onClick = onEditAutoMarkPlayed,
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

/**
 * Shortest ad in whole seconds. A valid number is saved as it is typed; blank means the default.
 * Values outside [AdSkipRepository.MIN_AD_SEC_RANGE] are shown as errors and not saved.
 */
@Composable
private fun ShortestAdField(value: Int?, onChange: (Int?) -> Unit) {
    var text by remember(value) { mutableStateOf(value?.toString().orEmpty()) }
    val range = AdSkipRepository.MIN_AD_SEC_RANGE
    val parsed = text.trim().toIntOrNull()
    val error = text.isNotBlank() && (parsed == null || parsed !in range)
    OutlinedTextField(
        value = text,
        onValueChange = { new ->
            text = new.filter(Char::isDigit).take(3)
            val n = text.toIntOrNull()
            when {
                text.isBlank() -> onChange(null)
                n != null && n in range -> onChange(n)
            }
        },
        label = { Text("Shortest ad (seconds)") },
        placeholder = { Text("${AdSkipRepository.MIN_REPEAT_MS / 1000}") },
        singleLine = true,
        isError = error,
        supportingText = {
            Text(
                if (error) {
                    "Between ${range.first} and ${range.last} seconds"
                } else {
                    "Leave empty for the default (${AdSkipRepository.MIN_REPEAT_MS / 1000}s)"
                },
            )
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    )
}
