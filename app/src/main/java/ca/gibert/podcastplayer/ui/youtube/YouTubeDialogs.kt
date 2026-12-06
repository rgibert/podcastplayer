package ca.gibert.podcastplayer.ui.youtube

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import ca.gibert.podcastplayer.youtube.ChannelResult
import ca.gibert.podcastplayer.youtube.YouTubeIds
import kotlinx.coroutines.launch

/** Pastes a YouTube video link for one episode. */
@Composable
fun YouTubeLinkDialog(
    initial: String?,
    onDismiss: () -> Unit,
    onSave: (videoId: String) -> Unit,
) {
    var text by remember { mutableStateOf(initial?.let { YouTubeIds.watchUrl(it) }.orEmpty()) }
    val videoId = remember(text) { YouTubeIds.videoId(text) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("YouTube video") },
        text = {
            Column {
                Text(
                    "Paste the link to this episode's video, to open it and read its comments.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Video link") },
                    placeholder = { Text("https://youtu.be/…") },
                    singleLine = true,
                    isError = text.isNotBlank() && videoId == null,
                    supportingText = {
                        if (text.isNotBlank() && videoId == null) Text("That isn't a YouTube video link")
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = videoId != null, onClick = { videoId?.let(onSave) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Sets a podcast's YouTube channel. Saving looks the channel up and matches its videos to
 * episodes, which can take a few seconds, so the dialog stays open until [onSave] returns.
 */
@Composable
fun YouTubeChannelDialog(
    currentId: String?,
    currentTitle: String?,
    hasApiKey: Boolean,
    onDismiss: () -> Unit,
    onSave: suspend (input: String?) -> ChannelResult,
    onDone: (ChannelResult) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(currentId?.let { "https://www.youtube.com/channel/$it" }.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun save(input: String?) {
        busy = true
        error = null
        scope.launch {
            val result = onSave(input)
            busy = false
            if (result is ChannelResult.Invalid) error = result.message else onDone(result)
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("YouTube channel") },
        text = {
            Column {
                Text(
                    "Episodes are linked to the channel's videos with matching titles, published within " +
                        "a few days of each other. New episodes are linked when feeds refresh.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (!currentTitle.isNullOrBlank() && currentTitle != currentId) {
                    Spacer(Modifier.height(8.dp))
                    Text("Now: $currentTitle", style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = { Text(if (hasApiKey) "Channel link or @handle" else "Channel link") },
                    placeholder = {
                        Text(if (hasApiKey) "@show or youtube.com/@show" else "youtube.com/channel/UC…")
                    },
                    singleLine = true,
                    enabled = !busy,
                    isError = error != null,
                    supportingText = { error?.let { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Matching episodes…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && text.isNotBlank(), onClick = { save(text) }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (currentId != null) {
                    TextButton(enabled = !busy, onClick = { save(null) }) { Text("Turn off") }
                }
                TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

/** The snackbar message for a finished channel change. */
fun ChannelResult.message(): String? = when (this) {
    is ChannelResult.Saved -> when (linked) {
        0 -> "Channel saved; no episodes matched yet"
        1 -> "Linked 1 episode to $title"
        else -> "Linked $linked episodes to $title"
    }
    ChannelResult.Cleared -> "YouTube channel turned off"
    is ChannelResult.Invalid -> message
}
