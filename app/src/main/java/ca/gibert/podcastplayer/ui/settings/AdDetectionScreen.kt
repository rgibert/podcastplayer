package ca.gibert.podcastplayer.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.adskip.AnalysisJob
import ca.gibert.podcastplayer.adskip.AnalysisStatus
import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.DownloadedAdStatus
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import kotlinx.coroutines.launch

/** Profile › Ad detection: every queued, running, failed and recent ad check. */
@Composable
fun AdDetectionScreen(onBack: () -> Unit, onOpenEpisode: (Long) -> Unit, onOpenCatalog: () -> Unit) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val allJobs by remember { c.adSkipRepository.analyses() }.collectAsStateWithLifecycle(emptyList())
    val downloads by remember { c.adSkipRepository.downloadedStatus() }.collectAsStateWithLifecycle(emptyList())
    val catalog by remember { c.adSkipRepository.catalogCounts() }.collectAsStateWithLifecycle(0 to 0)
    var confirmClear by remember { mutableStateOf(false) }
    // Podcasts whose checked episodes are shown; all collapsed at first.
    var expanded by rememberSaveable { mutableStateOf(longArrayOf()) }
    // Finished checks leave the queue; they're shown from the downloads list below.
    val jobs = allJobs.filter { it.status.state != AnalysisStatus.State.DONE }
    val busy = allJobs.filter { it.status.state == AnalysisStatus.State.RUNNING || it.status.state == AnalysisStatus.State.WAITING }
        .map { it.episodeId }.toSet()

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear the ad catalog?") },
            text = {
                Text(
                    "Known ads and \"Not an ad\" choices are forgotten for future checks. Ads already found " +
                        "in episodes stay.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch { c.adSkipRepository.clearCatalog() }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }

    ScreenScaffold(title = "Ad detection", onBack = onBack) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "Downloads of podcasts with Skip ads on are checked automatically, including any missed " +
                            "earlier (at app start and after each refresh). Checks run one at a time and wait while " +
                            "the battery is low. Use Check below to check an episode yourself: your checks go " +
                            "first, and an interrupted check picks up where it left off.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text("Ad catalog", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "${catalog.first} known ad${if (catalog.first == 1) "" else "s"}, " +
                            "${catalog.second} marked not an ad. Every episode checked, from any podcast, is " +
                            "searched for these. Ads not heard for 90 days are dropped.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (catalog.first + catalog.second > 0) {
                        Row {
                            TextButton(onClick = onOpenCatalog) { Text("Known ads") }
                            TextButton(onClick = { confirmClear = true }) { Text("Clear catalog") }
                        }
                    }
                }
            }
            if (jobs.isEmpty() && downloads.isEmpty()) {
                item {
                    Text(
                        "No downloaded episodes.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            listOf(AnalysisStatus.State.RUNNING, AnalysisStatus.State.WAITING, AnalysisStatus.State.FAILED).forEach { state ->
                val group = jobs.filter { it.status.state == state }
                if (group.isEmpty()) return@forEach
                item(key = "header-$state") {
                    SectionTitle(
                        when (state) {
                            AnalysisStatus.State.RUNNING -> "Checking"
                            AnalysisStatus.State.WAITING -> "Waiting"
                            AnalysisStatus.State.FAILED -> "Failed"
                            AnalysisStatus.State.DONE -> "Done"
                        },
                    )
                }
                items(group, key = { "${state.name}-${it.episodeId}" }) { job ->
                    JobRow(job, onOpen = { onOpenEpisode(job.episodeId) }, onRetry = { c.adSkipRepository.check(job.episodeId) })
                }
            }
            // Downloads not checked yet (and not already queued above): usually a short list.
            val unchecked = downloads.filter { !it.checked && it.episodeId !in busy }
            if (unchecked.isNotEmpty()) {
                item(key = "header-unchecked") { SectionTitle("Not checked (${unchecked.size})") }
                items(unchecked, key = { "unchecked-${it.episodeId}" }) { d ->
                    DownloadRow(
                        d,
                        busy = false,
                        showPodcast = true,
                        onOpen = { onOpenEpisode(d.episodeId) },
                        onCheck = { c.adSkipRepository.check(d.episodeId) },
                    )
                }
            }
            // Checked downloads, one collapsible row per podcast (already sorted by podcast title).
            val checked = downloads.filter { it.checked }.groupBy { it.podcastId }
            if (checked.isNotEmpty()) {
                item(key = "header-checked") {
                    SectionTitle("Checked (${checked.values.sumOf { it.size }} episodes)")
                }
                checked.forEach { (podcastId, episodes) ->
                    val open = podcastId in expanded
                    item(key = "podcast-$podcastId") {
                        PodcastGroupRow(
                            title = episodes.first().podcastTitle,
                            episodes = episodes.size,
                            ads = episodes.sumOf { it.ads },
                            skipping = episodes.first().adSkipMode != AdSkipMode.OFF,
                            expanded = open,
                            onToggle = {
                                expanded = if (open) expanded.filter { it != podcastId }.toLongArray() else expanded + podcastId
                            },
                        )
                    }
                    if (open) {
                        items(episodes, key = { "checked-${it.episodeId}" }) { d ->
                            DownloadRow(
                                d,
                                busy = d.episodeId in busy,
                                showPodcast = false,
                                onOpen = { onOpenEpisode(d.episodeId) },
                                onCheck = { c.adSkipRepository.check(d.episodeId) },
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PodcastGroupRow(
    title: String,
    episodes: Int,
    ads: Int,
    skipping: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = if (expanded) "Hide episodes" else "Show episodes", onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    "$episodes episode${if (episodes == 1) "" else "s"}",
                    when (ads) {
                        0 -> "no ads found"
                        1 -> "1 ad"
                        else -> "$ads ads"
                    },
                    if (skipping) null else "Skip ads off",
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
        )
    }
}

@Composable
private fun DownloadRow(
    d: DownloadedAdStatus,
    busy: Boolean,
    showPodcast: Boolean,
    onOpen: () -> Unit,
    onCheck: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val skipping = d.adSkipMode != AdSkipMode.OFF
    Row(
        modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Open episode", onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(d.episodeTitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    d.podcastTitle.takeIf { showPodcast },
                    when {
                        busy -> "checking…"
                        d.checked -> when (d.ads) {
                            0 -> "checked, no ads found"
                            1 -> "checked, 1 ad"
                            else -> "checked, ${d.ads} ads"
                        }
                        d.ads > 0 -> "${d.ads} ad chapter${if (d.ads == 1) "" else "s"}, not checked for repeats"
                        else -> "not checked"
                    },
                    if (skipping || !showPodcast) null else "Skip ads off",
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!busy) {
            TextButton(onClick = onCheck) { Text(if (d.checked) "Recheck" else "Check") }
        }
    }
}

@Composable
private fun JobRow(job: AnalysisJob, onOpen: () -> Unit, onRetry: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Open episode", onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(job.episodeTitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                job.podcastTitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val status = job.status
            when (status.state) {
                AnalysisStatus.State.RUNNING -> {
                    val p = status.progress ?: 0f
                    LinearProgressIndicator(
                        progress = { p },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                    Text("${(p * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                }
                AnalysisStatus.State.WAITING -> Unit
                AnalysisStatus.State.FAILED -> Text(
                    status.error ?: "Failed",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                AnalysisStatus.State.DONE -> Text(
                    when (job.adsFound) {
                        0 -> "No ads found"
                        1 -> "1 ad found"
                        else -> "${job.adsFound} ads found"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (job.status.state == AnalysisStatus.State.FAILED) {
            TextButton(onClick = onRetry) { Text("Retry") }
        }
    }
}

/** Label for an ad-skip mode; [global] names what Default currently means. */
fun adSkipLabel(mode: AdSkipMode, global: AdSkipMode? = null): String = when (mode) {
    AdSkipMode.DEFAULT -> "Default" + (global?.let { " (${adSkipLabel(it).lowercase()})" } ?: "")
    AdSkipMode.OFF -> "Off"
    AdSkipMode.BUTTON -> "Show a Skip button"
    AdSkipMode.AUTO -> "Skip automatically"
}
