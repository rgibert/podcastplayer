package ca.gibert.podcastplayer.ui.youtube

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ca.gibert.podcastplayer.data.db.EpisodeEntity
import ca.gibert.podcastplayer.data.db.YouTubeLinkSource
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.youtube.YouTubeIds
import kotlinx.coroutines.launch

/**
 * The episode's YouTube video, if it has one: watch it, read its comments, or change or remove the
 * link. Without one, a button to paste a link.
 */
@Composable
fun YouTubeSection(episode: EpisodeEntity, onOpenComments: () -> Unit) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val videoId = episode.youTubeVideo()
    var editing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        if (videoId == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { editing = true }) {
                    Icon(Icons.Outlined.SmartDisplay, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Link YouTube video")
                }
                if (episode.youtubeLinkSource == YouTubeLinkSource.REMOVED) {
                    TextButton(onClick = { scope.launch { c.youtube.resetLink(episode.id) } }) { Text("Undo remove") }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.SmartDisplay, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("On YouTube", style = MaterialTheme.typography.titleSmall)
                    Text(
                        when (episode.youtubeLinkSource) {
                            YouTubeLinkSource.MANUAL -> "Linked by you"
                            YouTubeLinkSource.CHANNEL -> if (episode.feedYouTubeVideo() != null) "From the feed" else "Matched from the show's channel"
                            else -> "From the feed"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "YouTube link options") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Change link") },
                            onClick = {
                                menu = false
                                editing = true
                            },
                        )
                        if (episode.youtubeLinkSource == YouTubeLinkSource.MANUAL) {
                            DropdownMenuItem(
                                text = { Text("Use automatic link") },
                                onClick = {
                                    menu = false
                                    scope.launch { c.youtube.resetLink(episode.id) }
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Remove link") },
                            onClick = {
                                menu = false
                                scope.launch { c.youtube.removeLink(episode.id) }
                            },
                        )
                    }
                }
            }
            Row {
                if (c.youtube.hasApiKey) {
                    TextButton(onClick = onOpenComments) {
                        Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Comments")
                    }
                }
                TextButton(onClick = { openVideo(context, videoId) }) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Watch")
                }
            }
        }
    }

    if (editing) {
        YouTubeLinkDialog(
            initial = videoId,
            onDismiss = { editing = false },
            onSave = { id ->
                editing = false
                scope.launch { c.youtube.linkVideo(episode.id, id) }
            },
        )
    }
}

/** Opens the video in the YouTube app, or the browser, at [startSec] when given. */
fun openVideo(context: android.content.Context, videoId: String, startSec: Long? = null) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(YouTubeIds.watchUrl(videoId, startSec))))
    }
}
