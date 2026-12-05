package ca.gibert.podcastplayer.sync

import ca.gibert.podcastplayer.data.db.PendingEpisodeAction
import ca.gibert.podcastplayer.data.db.SyncAction
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** One gPodder episode action, as sent and received by gPodder API v2 and Nextcloud GPodder Sync. */
@Serializable
data class GpodderEpisodeAction(
    val podcast: String,
    val episode: String,
    val guid: String? = null,
    val action: String,
    /** UTC, `yyyy-MM-ddTHH:mm:ss`. */
    val timestamp: String = "",
    val started: Long? = null,
    val position: Long? = null,
    val total: Long? = null,
    val device: String? = null,
)

@Serializable
data class GpodderSubscriptionChanges(
    val add: List<String> = emptyList(),
    val remove: List<String> = emptyList(),
    /** Server time in seconds; pass it back as `since` next time. */
    val timestamp: Long = 0,
)

@Serializable
data class GpodderEpisodeActions(
    val actions: List<GpodderEpisodeAction> = emptyList(),
    val timestamp: Long = 0,
)

@Serializable
internal data class GpodderSubscriptionUpload(val add: List<String>, val remove: List<String>)

@Serializable
internal data class GpodderDevice(val caption: String, val type: String)

/** gPodder timestamps: second precision, UTC, no zone suffix. Servers vary, so parsing is lenient. */
object GpodderTime {
    private val FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    fun format(epochMs: Long): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs).truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC).format(FORMAT)

    /** Epoch millis, or null if unreadable. Accepts a trailing `Z`/offset, fractions, or bare epoch seconds. */
    fun parse(raw: String): Long? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        s.toLongOrNull()?.let { return it * 1000 }
        runCatching { return Instant.parse(s).toEpochMilli() }
        runCatching { return java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }
        return runCatching {
            LocalDateTime.parse(s.take(19), FORMAT).toInstant(ZoneOffset.UTC).toEpochMilli()
        }.getOrNull()
    }
}

/** What a remote episode action means for the local episode. */
sealed interface RemoteChange {
    data object Played : RemoteChange
    data class Progress(val positionMs: Long) : RemoteChange
    data object Unplayed : RemoteChange
}

object SyncMapping {
    const val ACTION_PLAY = "play"
    const val ACTION_NEW = "new"

    fun toGpodder(p: PendingEpisodeAction, deviceId: String) = GpodderEpisodeAction(
        podcast = p.podcastUrl,
        episode = p.episodeUrl,
        guid = p.guid,
        action = when (p.action) {
            SyncAction.PLAY -> ACTION_PLAY
            SyncAction.NEW -> ACTION_NEW
        },
        timestamp = GpodderTime.format(p.timestamp),
        started = if (p.action == SyncAction.PLAY) p.startedSec ?: 0L else null,
        position = if (p.action == SyncAction.PLAY) p.positionSec ?: 0L else null,
        total = if (p.action == SyncAction.PLAY) p.totalSec else null,
        device = deviceId,
    )

    /**
     * Interprets a received action. A play within [playedThresholdSec] of the end counts as
     * played, matching how local playback marks episodes. Download/delete actions return null.
     */
    fun interpret(a: GpodderEpisodeAction, playedThresholdSec: Int): RemoteChange? =
        when (a.action.lowercase()) {
            ACTION_NEW -> RemoteChange.Unplayed
            ACTION_PLAY -> {
                val position = a.position?.takeIf { it >= 0 } ?: return null
                val total = a.total?.takeIf { it > 0 }
                if (total != null && position >= total - playedThresholdSec) {
                    RemoteChange.Played
                } else {
                    RemoteChange.Progress(position * 1000)
                }
            }
            else -> null
        }

    /**
     * Newest change wins. Remote timestamps have whole seconds, so this app's own uploads,
     * echoed back by the server, never count as newer than the local change they came from.
     */
    fun remoteWins(remoteMs: Long, localChangedMs: Long?, pendingMs: Long?): Boolean =
        remoteMs > (localChangedMs ?: 0) && (pendingMs == null || remoteMs > pendingMs)
}
