package ca.gibert.podcastplayer.ui.episode

import android.content.Intent
import android.net.Uri
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.view.View
import android.widget.TextView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PlaylistRemove
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.data.db.DownloadStatus
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.feed.Durations
import ca.gibert.podcastplayer.data.feed.EpisodeNumbers
import ca.gibert.podcastplayer.ui.common.Artwork
import ca.gibert.podcastplayer.ui.common.EpisodeStatusLine
import ca.gibert.podcastplayer.ui.common.Formats
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import ca.gibert.podcastplayer.ui.common.rememberEpisodeListContext
import ca.gibert.podcastplayer.ui.youtube.YouTubeSection

@Composable
fun EpisodeDetailScreen(
    episodeId: Long,
    onBack: () -> Unit,
    onOpenPodcast: (Long) -> Unit,
    onOpenComments: (Long) -> Unit,
) {
    val c = LocalContainer.current
    val item by remember(episodeId) { c.podcasts.episode(episodeId) }.collectAsStateWithLifecycle(null)
    val ctx = rememberEpisodeListContext()

    ScreenScaffold(title = "", onBack = onBack) { padding ->
        val ep = item ?: return@ScreenScaffold
        val e = ep.episode
        val isPlaying = ctx.playingId == e.id && ctx.isPlaying
        val queued = e.id in ctx.queuedIds
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Artwork(ep.artworkUrl, 72.dp)
                Spacer(Modifier.width(12.dp))
                Text(
                    ep.podcast.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { onOpenPodcast(ep.podcast.id) },
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(e.title, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                listOfNotNull(
                    EpisodeNumbers.label(e.episodeNumber, e.seasonNumber),
                    Formats.date(e.pubDate),
                    e.durationSec?.let(Durations::formatShort)).joinToString("  ·  "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            EpisodeStatusLine(ep, queued)
            Spacer(Modifier.height(16.dp))

            Button(
                onClick = { if (isPlaying) c.player.pause() else c.actions.play(e.id) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        isPlaying -> "Pause"
                        e.playedState == PlayedState.IN_PROGRESS -> "Resume"
                        else -> "Play"
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                if (queued) {
                    ActionButton(Icons.Outlined.PlaylistRemove, "Remove from Up Next") { c.actions.removeFromQueue(e.id) }
                } else {
                    ActionButton(Icons.AutoMirrored.Filled.PlaylistAdd, "Up Next") { c.actions.playLast(listOf(e.id)) }
                }
                val dl = ep.download
                when {
                    ep.isDownloaded -> ActionButton(Icons.Outlined.Delete, "Delete file") { c.actions.deleteDownload(listOf(e.id)) }
                    dl != null && (dl.status == DownloadStatus.RUNNING || dl.status == DownloadStatus.QUEUED) ->
                        ActionButton(Icons.Outlined.Close, "Cancel download") { c.actions.deleteDownload(listOf(e.id)) }
                    else -> ActionButton(
                        Icons.Outlined.Download,
                        if (dl?.status == DownloadStatus.FAILED) "Retry download" else "Download",
                    ) { c.actions.download(listOf(e.id)) }
                }
                if (e.playedState == PlayedState.PLAYED) {
                    ActionButton(Icons.Outlined.RadioButtonUnchecked, "Mark unplayed") { c.actions.markUnplayed(listOf(e.id)) }
                } else {
                    ActionButton(Icons.Outlined.CheckCircle, "Mark played") { c.actions.markPlayed(listOf(e.id)) }
                }
                if (e.archived) {
                    ActionButton(Icons.Outlined.Unarchive, "Unarchive") { c.actions.unarchive(listOf(e.id)) }
                } else {
                    ActionButton(Icons.Outlined.Archive, "Archive") { c.actions.archive(listOf(e.id)) }
                }
            }
            val failed = ep.download?.takeIf { d -> d.status == DownloadStatus.FAILED }
            failed?.errorMessage?.let { msg ->
                Text(
                    "Download failed: $msg",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            EpisodeAdsSection(ep) { ms ->
                if (ctx.playingId == e.id) c.player.seekTo(ms) else c.player.play(e.id, startPositionMs = ms)
            }
            YouTubeSection(e, onOpenComments = { onOpenComments(e.id) })
            Spacer(Modifier.height(12.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            ShowNotes(
                html = e.description.orEmpty(),
                onSeek = { ms ->
                    if (ctx.playingId == e.id) c.player.seekTo(ms) else c.player.play(e.id, startPositionMs = ms)
                },
            )
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun ActionButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier
            .clickable(onClick = onClick)
            .padding(8.dp)
            .width(72.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 2, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** HTML show notes with clickable links and hh:mm:ss timestamps that seek. */
@Composable
fun ShowNotes(html: String, onSeek: (Long) -> Unit) {
    val spanned = remember(html) { ShowNotesFormatter.format(html) }
    LinkedText(spanned, onSeek)
}

/** Formatted text whose web links open in the browser and `seek:` links call [onSeek] (millis). */
@Composable
fun LinkedText(spanned: Spanned, onSeek: (Long) -> Unit, modifier: Modifier = Modifier) {
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val linkColor = MaterialTheme.colorScheme.primary.toArgb()
    val bodySize = MaterialTheme.typography.bodyMedium.fontSize.value
    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { context ->
            TextView(context).apply {
                movementMethod = LinkMovementMethod.getInstance()
                textSize = bodySize
                setLineSpacing(0f, 1.2f)
            }
        },
        update = { view ->
            view.setTextColor(textColor)
            view.setLinkTextColor(linkColor)
            view.text = ShowNotesFormatter.bindClicks(spanned, onSeek) { url ->
                runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
        },
    )
}

object ShowNotesFormatter {
    private const val SEEK_SCHEME = "seek:"
    private val tokens = Regex("(<[^>]*>)|([^<]+)")
    val timestamp = Regex("""(?<![\d:])(?:(\d{1,2}):)?([0-5]?\d):([0-5]\d)(?![\d:])""")

    /** Seconds for a matched timestamp. */
    fun seconds(m: MatchResult): Long {
        val h = m.groupValues[1].toLongOrNull() ?: 0
        val min = m.groupValues[2].toLong()
        val s = m.groupValues[3].toLong()
        return h * 3600 + min * 60 + s
    }

    /** Wraps timestamps in text nodes (never inside tags or existing links) in seek: links. */
    fun linkTimestamps(html: String): String {
        val sb = StringBuilder()
        var inAnchor = false
        for (m in tokens.findAll(html)) {
            val tag = m.groups[1]?.value
            if (tag != null) {
                val lower = tag.lowercase()
                if (lower.startsWith("<a ") || lower == "<a>") inAnchor = true
                if (lower.startsWith("</a")) inAnchor = false
                sb.append(tag)
            } else {
                val text = m.value
                sb.append(
                    if (inAnchor) {
                        text
                    } else {
                        timestamp.replace(text) { t -> "<a href=\"$SEEK_SCHEME${seconds(t)}\">${t.value}</a>" }
                    },
                )
            }
        }
        return sb.toString()
    }

    private val webUrl = Regex("""\bhttps?://[^\s<>"]+""")

    /** Escapes plain text for [HtmlCompat.fromHtml]. */
    fun escapeHtml(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** Plain text (a comment) as HTML: escaped, web links and timestamps linked, line breaks kept. */
    fun plainToHtml(text: String): String {
        val sb = StringBuilder()
        var last = 0
        for (m in webUrl.findAll(text)) {
            // Leave trailing punctuation out of the link ("see https://x.com/a.").
            val url = m.value.trimEnd('.', ',', ')', '!', '?', ';', ':', '\'')
            sb.append(escapeHtml(text.substring(last, m.range.first)))
            sb.append("<a href=\"").append(escapeHtml(url)).append("\">").append(escapeHtml(url)).append("</a>")
            last = m.range.first + url.length
        }
        sb.append(escapeHtml(text.substring(last)))
        return linkTimestamps(sb.toString()).replace("\n", "<br>")
    }

    fun formatPlain(text: String): Spanned =
        HtmlCompat.fromHtml(plainToHtml(text), HtmlCompat.FROM_HTML_MODE_COMPACT)

    fun format(html: String): Spanned {
        // Plain-text notes: keep line breaks.
        val source = if (!html.contains('<')) html.replace("\n", "<br>") else html
        return HtmlCompat.fromHtml(linkTimestamps(source), HtmlCompat.FROM_HTML_MODE_COMPACT)
    }

    /** Swaps URLSpans for click handlers so seek links work and web links open externally. */
    fun bindClicks(spanned: Spanned, onSeek: (Long) -> Unit, onLink: (String) -> Unit): Spanned {
        val out = SpannableStringBuilder(spanned)
        for (span in out.getSpans(0, out.length, URLSpan::class.java)) {
            val start = out.getSpanStart(span)
            val end = out.getSpanEnd(span)
            val flags = out.getSpanFlags(span)
            val url = span.url
            out.removeSpan(span)
            out.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        if (url.startsWith(SEEK_SCHEME)) {
                            url.removePrefix(SEEK_SCHEME).toLongOrNull()?.let { onSeek(it * 1000) }
                        } else {
                            onLink(url)
                        }
                    }
                },
                start,
                end,
                flags,
            )
        }
        return out
    }
}
