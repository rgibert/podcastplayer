package ca.gibert.podcastplayer.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import ca.gibert.podcastplayer.adskip.AdSkipRepository.CatalogScan
import ca.gibert.podcastplayer.adskip.AdSkipRepository.CatalogUse
import ca.gibert.podcastplayer.data.db.CatalogEntryRow
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private enum class CatalogFilter(val label: String) {
    ALL("All"),
    ADS("Ads"),
    NOT_ADS("Not an ad"),
    UNUSED("In no episode"),
}

/**
 * Ad detection › Known ads: every catalog entry, where its audio is in the episodes with a stored
 * fingerprint (after a search), and ways to flip or forget entries that are wrong.
 */
@Composable
fun KnownAdsScreen(onBack: () -> Unit, onOpenEpisode: (Long) -> Unit) {
    val c = LocalContainer.current
    val repo = c.adSkipRepository
    val scope = rememberCoroutineScope()
    val entries by remember { repo.catalogEntries() }.collectAsStateWithLifecycle(emptyList())
    val scan by repo.catalogScan.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(CatalogFilter.ALL) }
    var open by rememberSaveable { mutableStateOf<Long?>(null) }
    var confirmDelete by remember { mutableStateOf<List<CatalogEntryRow>?>(null) }

    val finished = scan?.takeIf { it.done && it.error == null }
    fun unused(e: CatalogEntryRow) = finished != null && e.id in finished.searched && e.id !in finished.uses
    val unusedEntries = entries.filter(::unused)
    val shown = entries.filter {
        when (filter) {
            CatalogFilter.ALL -> true
            CatalogFilter.ADS -> !it.rejected
            CatalogFilter.NOT_ADS -> it.rejected
            CatalogFilter.UNUSED -> unused(it)
        }
    }

    confirmDelete?.let { doomed ->
        val restores = doomed.count { it.rejected && finished?.uses?.get(it.id).orEmpty().isNotEmpty() }
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(if (doomed.size == 1) "Forget this entry?" else "Forget ${doomed.size} entries?") },
            text = {
                Text(
                    "Future checks won't look for this audio. " +
                        if (restores > 0) {
                            "Episodes where a \"not an ad\" entry was found skip that audio again."
                        } else {
                            "Ads already found in episodes stay."
                        },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch { repo.deleteCatalogEntries(doomed, finished?.uses.orEmpty()) }
                }) { Text("Forget") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }

    ScreenScaffold(title = "Known ads", onBack = onBack) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                ScanHeader(
                    scan = scan,
                    unused = unusedEntries.size,
                    onScan = { repo.scanCatalog() },
                    onCancel = { repo.cancelCatalogScan() },
                    onForgetUnused = { confirmDelete = unusedEntries },
                )
            }
            item {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CatalogFilter.entries.forEach { f ->
                        if (f == CatalogFilter.UNUSED && finished == null) return@forEach
                        FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.label) })
                    }
                }
            }
            if (shown.isEmpty()) {
                item {
                    Text(
                        if (entries.isEmpty()) "The catalog is empty." else "Nothing here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            items(shown, key = { it.id }) { entry ->
                val uses = finished?.uses?.get(entry.id)
                val searched = finished != null && entry.id in finished.searched
                EntryRow(
                    entry = entry,
                    uses = uses.orEmpty(),
                    searched = searched,
                    expanded = open == entry.id,
                    onToggle = { open = if (open == entry.id) null else entry.id },
                    onFlip = { scope.launch { repo.setCatalogEntryRejected(entry.id, !entry.rejected, uses.orEmpty()) } },
                    onForget = { confirmDelete = listOf(entry) },
                    onOpenEpisode = onOpenEpisode,
                )
            }
        }
    }
}

@Composable
private fun ScanHeader(
    scan: CatalogScan?,
    unused: Int,
    onScan: () -> Unit,
    onCancel: () -> Unit,
    onForgetUnused: () -> Unit,
) {
    Column(Modifier.padding(16.dp)) {
        Text(
            "Ads and \"not an ad\" audio the app remembers. Every check searches new episodes for them. " +
                "Search episodes to see where each one is, in every episode checked so far (downloaded or not).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when {
            scan == null -> OutlinedButton(onClick = onScan, modifier = Modifier.padding(top = 8.dp)) { Text("Search episodes") }
            !scan.done -> {
                LinearProgressIndicator(progress = { scan.progress }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Searching… ${(scan.progress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onCancel) { Text("Stop") }
                }
            }
            scan.error != null -> {
                Text("Search failed: ${scan.error}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onScan) { Text("Try again") }
            }
            else -> {
                Text(
                    "Searched ${scan.episodes} episode${if (scan.episodes == 1) "" else "s"}: " +
                        "${scan.uses.size} of ${scan.searched.size} entries found, $unused in no episode.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Row {
                    TextButton(onClick = onScan) { Text("Search again") }
                    if (unused > 0) TextButton(onClick = onForgetUnused) { Text("Forget $unused not found") }
                }
            }
        }
    }
}

@Composable
private fun EntryRow(
    entry: CatalogEntryRow,
    uses: List<CatalogUse>,
    searched: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    onFlip: () -> Unit,
    onForget: () -> Unit,
    onOpenEpisode: (Long) -> Unit,
) {
    val date = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    Column(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    listOfNotNull(
                        if (entry.rejected) "Not an ad" else "Ad",
                        clock(entry.lengthMs),
                        entry.podcastTitle,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (entry.rejected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        "matched ${entry.matchCount}×",
                        "last ${date.format(Date(entry.lastSeenAt))}",
                        when {
                            !searched -> null
                            uses.isEmpty() -> "in no episode"
                            else -> uses.map { it.episodeId }.distinct().size.let { n -> "in $n episode${if (n == 1) "" else "s"}" }
                        },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null)
        }
        if (expanded) {
            Text(
                "First found ${date.format(Date(entry.firstSeenAt))}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!searched) {
                Text(
                    "Search episodes to see where it is.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            uses.sortedWith(compareBy({ it.podcastTitle }, { it.episodeTitle }, { it.startMs })).forEach { u ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable(onClickLabel = "Open episode") { onOpenEpisode(u.episodeId) }
                        .padding(vertical = 4.dp),
                ) {
                    Text(u.episodeTitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${u.podcastTitle} · ${clock(u.startMs)}–${clock(u.endMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row {
                TextButton(onClick = onFlip) { Text(if (entry.rejected) "It's an ad" else "Not an ad") }
                TextButton(onClick = onForget) { Text("Forget") }
            }
        }
    }
}

private fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
