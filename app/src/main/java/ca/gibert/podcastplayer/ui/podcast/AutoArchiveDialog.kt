package ca.gibert.podcastplayer.ui.podcast

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ca.gibert.podcastplayer.data.repo.AutoArchive

/**
 * Edits a podcast's auto-archive title pattern. [titles] are the podcast's unarchived episode
 * titles, used to preview the pattern and to offer archiving the existing matches on save.
 */
@Composable
fun AutoArchiveDialog(
    initial: String?,
    titles: List<String>,
    onDismiss: () -> Unit,
    onSave: (pattern: String?, archiveExisting: Boolean) -> Unit,
) {
    var pattern by remember { mutableStateOf(initial.orEmpty()) }
    var archiveExisting by remember { mutableStateOf(false) }
    val error = remember(pattern) { AutoArchive.error(pattern) }
    val matches = remember(pattern, titles) {
        val rule = AutoArchive.compile(pattern)
        if (rule == null) emptyList() else titles.filter { AutoArchive.matches(rule, it) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Auto-archive") },
        text = {
            Column {
                Text(
                    "New episodes whose title matches this regular expression are archived as they " +
                        "arrive, so they aren't notified, queued or downloaded. Matching ignores case.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = { Text("Title pattern") },
                    placeholder = { Text("e.g. trailer|bonus|^rerun") },
                    singleLine = true,
                    isError = error != null,
                    supportingText = {
                        when {
                            error != null -> Text(error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            pattern.isBlank() -> Text("Leave empty to turn off")
                            else -> Text("Matches ${matches.size} current episode${if (matches.size == 1) "" else "s"}")
                        }
                    },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
                matches.take(PREVIEW_COUNT).forEach {
                    Text(
                        "• $it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (matches.size > PREVIEW_COUNT) {
                    Text(
                        "and ${matches.size - PREVIEW_COUNT} more",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (matches.isNotEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(archiveExisting, role = Role.Checkbox) { archiveExisting = it }
                            .padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = archiveExisting, onCheckedChange = null)
                        Text("Also archive these ${matches.size} now", Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = error == null,
                onClick = { onSave(pattern.takeIf { it.isNotBlank() }, archiveExisting && matches.isNotEmpty()) },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private const val PREVIEW_COUNT = 3
