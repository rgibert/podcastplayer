package ca.gibert.podcastplayer.sync

import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.EpisodeEntity
import ca.gibert.podcastplayer.data.db.PendingEpisodeAction
import ca.gibert.podcastplayer.data.db.PendingSubscriptionChange
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.db.SyncAction

/**
 * Writes local changes to the sync outbox. Does nothing unless a sync service is set up,
 * so the outbox can't grow forever for users who never turn sync on.
 */
class SyncRecorder(
    private val db: AppDatabase,
    private val isEnabled: () -> Boolean,
    /** Called after something was recorded, to schedule an upload. */
    private val onRecorded: () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val sync get() = db.syncDao()

    suspend fun subscribed(feedUrl: String) = subscription(feedUrl, true)

    suspend fun unsubscribed(feedUrl: String) = subscription(feedUrl, false)

    private suspend fun subscription(feedUrl: String, subscribed: Boolean) {
        if (!isEnabled()) return
        sync.upsertSubscriptionChange(PendingSubscriptionChange(feedUrl, subscribed, clock()))
        onRecorded()
    }

    /** Playback stopped part-way through an episode. */
    suspend fun progress(episodeId: Long, positionMs: Long, durationMs: Long?) {
        if (!isEnabled()) return
        val (episode, feedUrl) = load(episodeId) ?: return
        val total = durationMs?.takeIf { it > 0 }?.div(1000) ?: episode.durationSec
        sync.upsertAction(
            PendingEpisodeAction(
                podcastUrl = feedUrl,
                episodeUrl = episode.enclosureUrl,
                guid = episode.guid,
                action = SyncAction.PLAY,
                timestamp = clock(),
                startedSec = 0,
                positionSec = positionMs / 1000,
                totalSec = total?.takeIf { it > 0 },
            ),
        )
        onRecorded()
    }

    suspend fun played(episodeIds: List<Long>) = record(episodeIds) { e, feedUrl, now -> playedAction(e, feedUrl, now) }

    suspend fun unplayed(episodeIds: List<Long>) = record(episodeIds) { e, feedUrl, now ->
        PendingEpisodeAction(feedUrl, e.enclosureUrl, e.guid, SyncAction.NEW, now)
    }

    /**
     * Queues everything already on this device when sync is first set up: all subscriptions,
     * and the state of every played or in-progress episode, stamped with when it changed so a
     * newer state on the server still wins.
     */
    suspend fun seedFromLibrary() {
        if (!isEnabled()) return
        val now = clock()
        val podcasts = db.podcastDao().getAll()
        val feedById = podcasts.associate { it.id to it.feedUrl }
        podcasts.forEach { sync.upsertSubscriptionChange(PendingSubscriptionChange(it.feedUrl, true, it.subscribedAt)) }
        for (e in db.episodeDao().touched()) {
            val feedUrl = feedById[e.podcastId] ?: continue
            val changedAt = maxOf(e.lastPlayedAt ?: 0, e.playedAt ?: 0).takeIf { it > 0 } ?: now
            when (e.playedState) {
                PlayedState.PLAYED -> sync.upsertAction(playedAction(e, feedUrl, changedAt))
                PlayedState.IN_PROGRESS -> if (e.positionMs > 0) {
                    sync.upsertAction(
                        PendingEpisodeAction(
                            feedUrl, e.enclosureUrl, e.guid, SyncAction.PLAY, changedAt,
                            startedSec = 0, positionSec = e.positionMs / 1000, totalSec = e.durationSec?.takeIf { it > 0 },
                        ),
                    )
                }
                PlayedState.UNPLAYED -> Unit
            }
        }
        onRecorded()
    }

    private suspend fun record(
        episodeIds: List<Long>,
        build: (EpisodeEntity, String, Long) -> PendingEpisodeAction,
    ) {
        if (!isEnabled() || episodeIds.isEmpty()) return
        val now = clock()
        var any = false
        for (id in episodeIds) {
            val (episode, feedUrl) = load(id) ?: continue
            sync.upsertAction(build(episode, feedUrl, now))
            any = true
        }
        if (any) onRecorded()
    }

    private suspend fun load(episodeId: Long): Pair<EpisodeEntity, String>? {
        val e = db.episodeDao().get(episodeId) ?: return null
        val p = db.podcastDao().get(e.podcastId) ?: return null
        return e to p.feedUrl
    }

    private fun playedAction(e: EpisodeEntity, feedUrl: String, at: Long): PendingEpisodeAction {
        // gPodder has no "played" action: a play that reached the end means played.
        // With no known duration, 1/1 still reads as finished to every client.
        val total: Long = e.durationSec?.takeIf { it > 0 } ?: 1L
        return PendingEpisodeAction(feedUrl, e.enclosureUrl, e.guid, SyncAction.PLAY, at, startedSec = 0L, positionSec = total, totalSec = total)
    }
}
