package ca.gibert.podcastplayer.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.adskip.AdSkipRepository
import ca.gibert.podcastplayer.data.db.EpisodeSegmentEntity
import ca.gibert.podcastplayer.data.feed.Durations
import ca.gibert.podcastplayer.ui.common.LocalContainer

/** Moves the start and end of an ad marked by hand. [onSeek] plays the episode from a position. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdjustAdSheet(segment: EpisodeSegmentEntity, onSeek: (Long) -> Unit, onDismiss: () -> Unit) {
    val c = LocalContainer.current
    var start by remember(segment.id) { mutableLongStateOf(segment.startMs) }
    var end by remember(segment.id) { mutableLongStateOf(segment.endMs) }
    val player by c.player.state.collectAsStateWithLifecycle()
    val playing = player.hasMedia && player.episodeId == segment.episodeId
    val duration = player.durationMs.takeIf { playing && it > 0 } ?: Long.MAX_VALUE
    val length = end - start
    val valid = length in MIN_LENGTH_MS..AdSkipRepository.MAX_REPEAT_MS.toLong()

    // Listening to the edges must not skip the ad.
    DisposableEffect(Unit) {
        c.adSkipper.holdAutoSkip(true)
        onDispose { c.adSkipper.holdAutoSkip(false) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("Adjust ad", style = MaterialTheme.typography.titleMedium)
            Edge("Start", start, player.positionMs.takeIf { playing }, onSeek) { start = it.coerceIn(0, duration) }
            Edge("End", end, player.positionMs.takeIf { playing }, onSeek) { end = it.coerceIn(0, duration) }
            Text(
                when {
                    length < MIN_LENGTH_MS -> "The end must be after the start"
                    !valid -> "An ad can be at most ${AdSkipRepository.MAX_REPEAT_MS / 60_000} minutes long"
                    else -> "Length ${Durations.format(length / 1000)}"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (valid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Button(
                    enabled = valid,
                    onClick = {
                        if (start != segment.startMs || end != segment.endMs) c.adMarker.adjust(segment, start, end)
                        onDismiss()
                    },
                ) { Text("Save") }
            }
        }
    }
}

@Composable
private fun Edge(name: String, valueMs: Long, positionMs: Long?, onSeek: (Long) -> Unit, onChange: (Long) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$name  ${Durations.format(valueMs / 1000)}", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = { onSeek(valueMs) }) { Text("Play from here") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (seconds in listOf(-5, -1, 1, 5)) {
                OutlinedButton(
                    onClick = { onChange(valueMs + seconds * 1000L) },
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.weight(1f).semantics {
                        contentDescription = "$name ${kotlin.math.abs(seconds)} seconds ${if (seconds < 0) "earlier" else "later"}"
                    },
                ) { Text(if (seconds > 0) "+${seconds}s" else "−${-seconds}s") }
            }
        }
        if (positionMs != null) {
            TextButton(onClick = { onChange(positionMs) }) { Text("Set to now (${Durations.format(positionMs / 1000)})") }
        }
    }
}

private const val MIN_LENGTH_MS = 1_000L
