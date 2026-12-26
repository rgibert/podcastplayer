package ca.gibert.podcastplayer.ui.episode

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.adskip.AnalysisStatus
import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.resolve
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.data.db.EpisodeSegmentEntity
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast
import ca.gibert.podcastplayer.data.db.SegmentSource
import ca.gibert.podcastplayer.data.feed.Durations
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.player.AdjustAdSheet
import kotlinx.coroutines.launch

/**
 * The ads found in an episode, with where each came from. Tapping one plays from its start;
 * "Not an ad" / "Restore" toggle whether it is skipped; ones marked by hand can be adjusted or removed. Shown when the podcast skips ads, the
 * episode is downloaded (so it can be checked), or it already has segments.
 */
@Composable
fun EpisodeAdsSection(item: EpisodeWithPodcast, onSeek: (Long) -> Unit) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val episodeId = item.episode.id
    val settings by remember(item.podcast.id) { c.podcasts.podcastSettings(item.podcast.id) }
        .collectAsStateWithLifecycle(null)
    val segments by remember(episodeId) { c.adSkipRepository.segments(episodeId) }
        .collectAsStateWithLifecycle(emptyList())
    val analysis by remember(episodeId) { c.adSkipRepository.analysis(episodeId) }
        .collectAsStateWithLifecycle(null)
    val analyzed by remember(episodeId) { c.adSkipRepository.analyzed(episodeId) }
        .collectAsStateWithLifecycle(false)

    val global by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    val mode = (settings?.adSkipMode ?: AdSkipMode.DEFAULT).resolve(global.adSkipMode)
    if (mode == AdSkipMode.OFF && segments.isEmpty() && !item.isDownloaded) return

    val active = segments.filter { !it.rejected }
    Spacer(Modifier.height(12.dp))
    HorizontalDivider()
    Spacer(Modifier.height(12.dp))
    Text("Ads", style = MaterialTheme.typography.titleMedium)
    Text(
        when {
            active.isEmpty() -> "None found"
            else -> "${active.size} found · ${Durations.format(active.sumOf { it.endMs - it.startMs } / 1000)} in total"
        } + if (mode == AdSkipMode.OFF) " · skipping is off for this podcast" else "",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val state = analysis?.state
    val busy = state == AnalysisStatus.State.RUNNING || state == AnalysisStatus.State.WAITING
    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (busy) {
            val p = analysis?.progress
            if (p != null) {
                CircularProgressIndicator(progress = { p }, modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
            } else {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            }
            Spacer(Modifier.width(8.dp))
        }
        Text(
            when {
                state == AnalysisStatus.State.RUNNING ->
                    "Looking for repeated ads… ${((analysis?.progress ?: 0f) * 100).toInt()}%"
                state == AnalysisStatus.State.WAITING -> "Waiting to look for repeated ads"
                state == AnalysisStatus.State.FAILED -> "Check failed: ${analysis?.error}"
                analyzed -> "Compared with other downloaded episodes of this podcast"
                item.isDownloaded -> "Repeated ads haven't been checked yet"
                else -> "Download the episode to look for repeated ads"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (state == AnalysisStatus.State.FAILED) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.weight(1f),
        )
        if (item.isDownloaded && !busy) {
            TextButton(onClick = { c.adSkipRepository.check(episodeId) }) {
                Text(if (analyzed) "Check again" else "Check for ads")
            }
        }
    }
    var adjusting by remember(episodeId) { mutableStateOf<EpisodeSegmentEntity?>(null) }
    adjusting?.let { AdjustAdSheet(it, onSeek = onSeek, onDismiss = { adjusting = null }) }
    Spacer(Modifier.height(4.dp))
    for (segment in segments) {
        SegmentRow(
            segment,
            onClick = { onSeek(segment.startMs) },
            onAdjust = { adjusting = segment },
            onRemove = { c.adMarker.remove(segment) },
            onToggle = {
                scope.launch {
                    if (segment.rejected) c.adSkipRepository.restore(segment.id) else c.adSkipRepository.reject(segment.id)
                }
            },
        )
    }
}

@Composable
private fun SegmentRow(
    segment: EpisodeSegmentEntity,
    onClick: () -> Unit,
    onAdjust: () -> Unit,
    onRemove: () -> Unit,
    onToggle: () -> Unit,
) {
    val length = (segment.endMs - segment.startMs) / 1000
    val source = when (segment.source) {
        SegmentSource.CHAPTER_FEED, SegmentSource.CHAPTER_ID3 -> "Chapter" + (segment.label?.let { ": $it" } ?: "")
        // Matched audio is repeated elsewhere by definition; only chapters need saying.
        SegmentSource.REPEAT -> null
        SegmentSource.MANUAL -> "Marked by you"
    }
    val faded = if (segment.rejected) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Play from here", onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "${Durations.format(segment.startMs / 1000)} – ${Durations.format(segment.endMs / 1000)}  ·  " +
                    Durations.format(length),
                style = MaterialTheme.typography.bodyMedium,
                color = faded,
                textDecoration = if (segment.rejected) TextDecoration.LineThrough else null,
            )
            val detail = listOfNotNull(source, if (segment.rejected) "not an ad" else null).joinToString(" · ")
            if (detail.isNotEmpty()) {
                Text(
                    detail.replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (segment.source == SegmentSource.MANUAL && !segment.rejected) {
            TextButton(onClick = onAdjust) { Text("Adjust") }
            TextButton(onClick = onRemove) { Text("Remove") }
            return@Row
        }
        TextButton(onClick = onToggle) { Text(if (segment.rejected) "Restore" else "Not an ad") }
    }
}
