package ca.gibert.podcastplayer.ui.player

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.data.db.PodcastSettingsEntity
import ca.gibert.podcastplayer.data.feed.Durations
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.playback.SleepState
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.settings.SectionTitle
import ca.gibert.podcastplayer.ui.settings.SwitchRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private fun roundSpeed(v: Float) = ((v * 10).roundToInt() / 10f).coerceIn(0.5f, 3.0f)

fun formatSpeed(v: Float): String = if (v == v.toInt().toFloat()) "${v.toInt()}.0x" else "${roundSpeed(v)}x"

/** Speed, trim silence and volume boost controls. */
@Composable
fun EffectsEditor(
    speed: Float,
    trimSilence: Boolean,
    volumeBoost: Boolean,
    onSpeed: (Float) -> Unit,
    onTrim: (Boolean) -> Unit,
    onBoost: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Playback speed", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            FilledTonalIconButton(onClick = { onSpeed(roundSpeed(speed - 0.1f)) }) {
                Icon(Icons.Filled.Remove, contentDescription = "Slower")
            }
            Text(
                formatSpeed(speed),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            FilledTonalIconButton(onClick = { onSpeed(roundSpeed(speed + 0.1f)) }) {
                Icon(Icons.Filled.Add, contentDescription = "Faster")
            }
        }
        Slider(
            value = speed,
            onValueChange = { onSpeed(roundSpeed(it)) },
            valueRange = 0.5f..3.0f,
            steps = 24,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        SwitchRow("Trim silence", trimSilence, "Skips quiet gaps in speech", onChange = onTrim)
        SwitchRow("Volume boost", volumeBoost, "Makes voices louder", onChange = onBoost)
    }
}

/** Effects sheet for the playing episode: global, or this podcast only. */
@Composable
fun EffectsSheetContent(podcastId: Long?) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    val podcastSettings by remember(podcastId) {
        podcastId?.let { c.podcasts.podcastSettings(it) } ?: kotlinx.coroutines.flow.flowOf(null)
    }.collectAsStateWithLifecycle(null)

    val ps = podcastSettings
    val override = ps?.effectsOverride == true
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        SectionTitle("Playback effects")
        if (ps != null) {
            SwitchRow("Only for this podcast", override, if (override) "Custom effects" else "Using global effects") { on ->
                val g = settings.effects
                val updated: PodcastSettingsEntity = if (on && !ps.effectsOverride) {
                    ps.copy(effectsOverride = true, speed = g.speed, trimSilence = g.trimSilence, volumeBoost = g.volumeBoost)
                } else {
                    ps.copy(effectsOverride = on)
                }
                scope.launch { c.podcasts.updateSettings(updated) }
            }
        }
        if (override && ps != null) {
            EffectsEditor(
                ps.speed, ps.trimSilence, ps.volumeBoost,
                onSpeed = { v -> scope.launch { c.podcasts.updateSettings(ps.copy(speed = v)) } },
                onTrim = { v -> scope.launch { c.podcasts.updateSettings(ps.copy(trimSilence = v)) } },
                onBoost = { v -> scope.launch { c.podcasts.updateSettings(ps.copy(volumeBoost = v)) } },
            )
        } else {
            val e = settings.effects
            EffectsEditor(
                e.speed, e.trimSilence, e.volumeBoost,
                onSpeed = { v -> scope.launch { c.settings.update { it.copy(effects = it.effects.copy(speed = v)) } } },
                onTrim = { v -> scope.launch { c.settings.update { it.copy(effects = it.effects.copy(trimSilence = v)) } } },
                onBoost = { v -> scope.launch { c.settings.update { it.copy(effects = it.effects.copy(volumeBoost = v)) } } },
            )
        }
    }
}

@Composable
fun SleepTimerSheetContent(onDone: () -> Unit) {
    val timer = LocalContainer.current.sleepTimer
    val state by timer.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        SectionTitle("Sleep timer")
        when (val s = state) {
            is SleepState.Timed -> {
                var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
                LaunchedEffect(s) {
                    while (true) {
                        now = SystemClock.elapsedRealtime()
                        delay(1000)
                    }
                }
                val remaining = ((s.endsAtElapsed - now) / 1000).coerceAtLeast(0)
                Text(
                    Durations.format(remaining),
                    style = MaterialTheme.typography.displaySmall,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(16.dp),
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                ) {
                    FilledTonalButton(onClick = { timer.extend(5) }) { Text("+5 min") }
                    OutlinedButton(onClick = {
                        timer.cancel()
                        onDone()
                    }) { Text("Cancel timer") }
                }
            }
            SleepState.EndOfEpisode -> {
                Text("Stopping at the end of this episode", Modifier.padding(16.dp))
                OutlinedButton(
                    onClick = {
                        timer.cancel()
                        onDone()
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) { Text("Cancel timer") }
            }
            SleepState.Off -> {
                listOf(5, 10, 15, 30, 45, 60).forEach { m ->
                    SheetOption("$m minutes") {
                        timer.start(m)
                        onDone()
                    }
                }
                SheetOption("End of episode") {
                    timer.startEndOfEpisode()
                    onDone()
                }
            }
        }
    }
}

@Composable
private fun SheetOption(label: String, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    )
}
