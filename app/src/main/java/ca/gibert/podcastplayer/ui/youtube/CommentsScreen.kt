package ca.gibert.podcastplayer.ui.youtube

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import ca.gibert.podcastplayer.ui.common.rememberEpisodeListContext
import ca.gibert.podcastplayer.ui.episode.LinkedText
import ca.gibert.podcastplayer.ui.episode.ShowNotesFormatter
import ca.gibert.podcastplayer.youtube.CommentOrder
import ca.gibert.podcastplayer.youtube.YouTubeComment
import ca.gibert.podcastplayer.youtube.YouTubeThread
import ca.gibert.podcastplayer.youtube.YouTubeVideoInfo
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

/** The YouTube comments on an episode's video. Timestamps in them seek the episode. */
@Composable
fun CommentsScreen(episodeId: Long, onBack: () -> Unit) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val item by remember(episodeId) { c.podcasts.episode(episodeId) }.collectAsStateWithLifecycle(null)
    val ctx = rememberEpisodeListContext()
    val videoId = item?.episode?.youTubeVideo()

    var order by rememberSaveable { mutableStateOf(CommentOrder.TOP) }
    var video by remember(videoId) { mutableStateOf<YouTubeVideoInfo?>(null) }
    val threads = remember(videoId, order) { mutableStateListOf<YouTubeThread>() }
    var nextPage by remember(videoId, order) { mutableStateOf<String?>(null) }
    var loading by remember(videoId, order) { mutableStateOf(false) }
    var error by remember(videoId, order) { mutableStateOf<String?>(null) }
    // Replies loaded beyond the ones the list includes, by thread id.
    val moreReplies = remember(videoId) { mutableStateMapOf<String, List<YouTubeComment>>() }
    val expanded = remember(videoId) { mutableStateMapOf<String, Boolean>() }

    suspend fun loadPage(token: String?) {
        val id = videoId ?: return
        loading = true
        error = null
        try {
            val page = c.youtube.comments(id, order, token)
            if (token == null) threads.clear()
            // A comment can move between pages while paging; list keys must stay unique.
            val seen = threads.mapTo(HashSet()) { it.comment.id }
            threads += page.items.filter { seen.add(it.comment.id) }
            nextPage = page.nextPageToken
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            c.youtube.report(e, "comments")
            error = e.message ?: "Couldn't load comments"
        } finally {
            loading = false
        }
    }

    LaunchedEffect(videoId) {
        val id = videoId ?: return@LaunchedEffect
        video = try {
            c.youtube.video(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            c.youtube.report(e, "video")
            null
        }
    }
    LaunchedEffect(videoId, order) { loadPage(null) }

    fun seek(ms: Long) {
        if (ctx.playingId == episodeId) c.player.seekTo(ms) else c.player.play(episodeId, startPositionMs = ms)
    }

    ScreenScaffold(
        title = "Comments",
        onBack = onBack,
        actions = {
            if (videoId != null) {
                IconButton(onClick = { openVideo(context, videoId) }) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = "Open in YouTube")
                }
            }
        },
    ) { padding ->
        if (videoId == null) {
            Message("This episode has no YouTube video", Modifier.padding(padding))
            return@ScreenScaffold
        }
        if (!c.youtube.hasApiKey) {
            Message("Comments need a YouTube API key in this build", Modifier.padding(padding))
            return@ScreenScaffold
        }
        val listState = rememberLazyListState()
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = listState) {
            item(key = "header") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        video?.title ?: item?.episode?.title.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val sub = listOfNotNull(
                        video?.channelTitle,
                        video?.commentCount?.let { "${compact(it)} comment${if (it == 1L) "" else "s"}" },
                    )
                    if (sub.isNotEmpty()) {
                        Text(
                            sub.joinToString("  ·  "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        CommentOrder.entries.forEachIndexed { i, o ->
                            SegmentedButton(
                                selected = order == o,
                                onClick = { order = o },
                                shape = SegmentedButtonDefaults.itemShape(i, CommentOrder.entries.size),
                            ) { Text(if (o == CommentOrder.TOP) "Top" else "Newest") }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Times in comments jump to that point in the episode. They're the video's times, so " +
                            "they can be a little off if the audio has different ads or intro.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider()
            }
            items(threads, key = { it.comment.id }) { thread ->
                val shownReplies = moreReplies[thread.comment.id] ?: thread.replies
                val isExpanded = expanded[thread.comment.id] == true
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    CommentRow(thread.comment, onSeek = ::seek)
                    if (thread.totalReplyCount > 0) {
                        TextButton(
                            onClick = { expanded[thread.comment.id] = !isExpanded },
                            modifier = Modifier.padding(start = 36.dp),
                        ) {
                            Text(
                                if (isExpanded) "Hide replies"
                                else "${thread.totalReplyCount} repl${if (thread.totalReplyCount == 1) "y" else "ies"}",
                            )
                        }
                    }
                    if (isExpanded) {
                        Column(Modifier.padding(start = 44.dp)) {
                            shownReplies.forEach { reply ->
                                CommentRow(reply, onSeek = ::seek, small = true)
                                Spacer(Modifier.height(8.dp))
                            }
                            if (shownReplies.size < thread.totalReplyCount) {
                                var loadingReplies by remember { mutableStateOf(false) }
                                TextButton(
                                    enabled = !loadingReplies,
                                    onClick = {
                                        loadingReplies = true
                                        scope.launch {
                                            try {
                                                moreReplies[thread.comment.id] = loadAllReplies(c.youtube, thread.comment.id)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                c.youtube.report(e, "replies")
                                                error = e.message ?: "Couldn't load replies"
                                            } finally {
                                                loadingReplies = false
                                            }
                                        }
                                    },
                                ) { Text(if (loadingReplies) "Loading…" else "Show all replies") }
                            }
                        }
                    }
                }
                HorizontalDivider()
            }
            item(key = "footer") {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator()
                        error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                error.orEmpty(),
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { scope.launch { loadPage(if (threads.isEmpty()) null else nextPage) } }) {
                                Text("Try again")
                            }
                        }
                        nextPage != null -> OutlinedButton(onClick = { scope.launch { loadPage(nextPage) } }) {
                            Text("More comments")
                        }
                        threads.isEmpty() -> Text(
                            "No comments yet",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** Every reply to a comment (a page of 50 costs one quota unit). */
private suspend fun loadAllReplies(
    youtube: ca.gibert.podcastplayer.youtube.YouTubeRepository,
    parentId: String,
): List<YouTubeComment> {
    val all = mutableListOf<YouTubeComment>()
    var token: String? = null
    do {
        val page = youtube.replies(parentId, token)
        all += page.items
        token = page.nextPageToken
    } while (token != null && all.size < MAX_REPLIES)
    return all.sortedBy { it.publishedAt }
}

private const val MAX_REPLIES = 500

@Composable
private fun CommentRow(comment: YouTubeComment, onSeek: (Long) -> Unit, small: Boolean = false) {
    val avatar = if (small) 24.dp else 32.dp
    val text = remember(comment.text) { ShowNotesFormatter.formatPlain(comment.text) }
    Row {
        Box(
            Modifier
                .size(avatar)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (comment.authorImageUrl != null) {
                AsyncImage(model = comment.authorImageUrl, contentDescription = null, modifier = Modifier.size(avatar))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(comment.author, style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                Text(
                    relative(comment.publishedAt) + if (comment.edited) " (edited)" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            LinkedText(text, onSeek)
            if (comment.likeCount > 0) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                    Icon(
                        Icons.Outlined.ThumbUp,
                        contentDescription = "Likes",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        compact(comment.likeCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun Message(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun relative(epochMs: Long): String =
    DateUtils.getRelativeTimeSpanString(epochMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

/** 1234 → "1.2K", like YouTube. */
private fun compact(n: Long): String = when {
    n >= 1_000_000 -> "%.1fM".format(Locale.getDefault(), n / 1_000_000.0).replace(".0M", "M")
    n >= 10_000 -> "${n / 1000}K"
    n >= 1_000 -> "%.1fK".format(Locale.getDefault(), n / 1000.0).replace(".0K", "K")
    else -> NumberFormat.getIntegerInstance().format(n)
}
