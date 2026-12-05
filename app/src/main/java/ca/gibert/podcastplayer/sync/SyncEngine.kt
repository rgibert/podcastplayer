package ca.gibert.podcastplayer.sync

import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.PlayedState
import ca.gibert.podcastplayer.data.repo.PodcastRepository
import ca.gibert.podcastplayer.data.settings.SettingsStore
import ca.gibert.podcastplayer.monitoring.ErrorReports
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class SyncResult(
    val uploadedSubscriptions: Int = 0,
    val uploadedActions: Int = 0,
    val subscribed: Int = 0,
    val unsubscribed: Int = 0,
    val episodesUpdated: Int = 0,
    val failedFeeds: Int = 0,
)

/**
 * One sync run against the configured gPodder-compatible service:
 * upload subscription changes → apply remote subscription changes → apply remote episode
 * actions → upload pending episode actions. Each step advances its own `since` marker only
 * after it succeeds, so a failed run is simply repeated.
 */
class SyncEngine(
    private val db: AppDatabase,
    private val prefs: SyncPrefs,
    private val podcasts: PodcastRepository,
    private val settings: SettingsStore,
    private val serviceFor: (SyncAccount) -> SyncService,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private val sync get() = db.syncDao()
    private val episodes get() = db.episodeDao()

    /** Runs a sync if a service is set up; returns null when sync is off. Errors are recorded and rethrown. */
    suspend fun runIfConfigured(): SyncResult? {
        val account = prefs.account() ?: return null
        return lock.withLock {
            try {
                run(account, serviceFor(account)).also { prefs.recordSync(clock(), null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "sync", url = account.serverUrl, tags = mapOf("provider" to account.provider.name))
                prefs.recordSync(clock(), userMessage(e))
                throw e
            }
        }
    }

    private suspend fun run(account: SyncAccount, service: SyncService): SyncResult {
        if (!prefs.deviceRegistered) {
            service.registerDevice()
            prefs.deviceRegistered = true
        }

        // 1. Local subscription changes.
        val subChanges = sync.pendingSubscriptionChanges()
        if (subChanges.isNotEmpty()) {
            service.uploadSubscriptions(
                add = subChanges.filter { it.subscribed }.map { it.feedUrl },
                remove = subChanges.filterNot { it.subscribed }.map { it.feedUrl },
            )
            subChanges.forEach { sync.deleteSubscriptionChange(it.feedUrl, it.timestamp) }
        }

        // 2. Remote subscription changes.
        val remoteSubs = service.subscriptionChanges(prefs.subscriptionsSince)
        var subscribed = 0
        var unsubscribed = 0
        var failedFeeds = 0
        for (url in remoteSubs.remove) {
            val local = podcasts.findByFeedUrl(url) ?: continue
            podcasts.unsubscribe(local.id, record = false)
            unsubscribed++
        }
        for (url in remoteSubs.add) {
            if (url in remoteSubs.remove || podcasts.findByFeedUrl(url) != null) continue
            try {
                podcasts.subscribe(url, record = false)
                subscribed++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "sync_subscribe", url = url)
                failedFeeds++
            }
        }
        // Keep the marker where it was if a feed failed, so the next run retries it.
        // Re-applying the rest is harmless: adds and removes are idempotent.
        if (failedFeeds == 0) prefs.subscriptionsSince = remoteSubs.timestamp

        // 3. Remote episode actions.
        val remote = service.episodeActions(prefs.actionsSince)
        val threshold = settings.current().playedThresholdSec
        var updated = 0
        for (action in remote.actions.sortedBy { GpodderTime.parse(it.timestamp) ?: 0 }) {
            if (apply(action, threshold)) updated++
        }
        prefs.actionsSince = remote.timestamp

        // 4. Local episode actions.
        val pending = sync.pendingActions()
        for (batch in pending.chunked(UPLOAD_BATCH)) {
            service.uploadEpisodeActions(batch.map { SyncMapping.toGpodder(it, account.deviceId) })
            batch.forEach { sync.deleteAction(it.podcastUrl, it.episodeUrl, it.timestamp) }
        }

        return SyncResult(
            uploadedSubscriptions = subChanges.size,
            uploadedActions = pending.size,
            subscribed = subscribed,
            unsubscribed = unsubscribed,
            episodesUpdated = updated,
            failedFeeds = failedFeeds,
        )
    }

    /** Applies one remote action if it is newer than what this device has. Never re-records it. */
    private suspend fun apply(action: GpodderEpisodeAction, playedThresholdSec: Int): Boolean {
        val change = SyncMapping.interpret(action, playedThresholdSec) ?: return false
        val at = GpodderTime.parse(action.timestamp) ?: return false
        val podcast = podcasts.findByFeedUrl(action.podcast) ?: return false
        val episode = action.guid?.let { episodes.byGuid(podcast.id, it) }
            ?: episodes.byEnclosure(podcast.id, action.episode)
            ?: return false
        val localChanged = maxOf(episode.lastPlayedAt ?: 0, episode.playedAt ?: 0)
        val pending = sync.pendingAction(podcast.feedUrl, episode.enclosureUrl)?.timestamp
        if (!SyncMapping.remoteWins(at, localChanged, pending)) return false

        when (change) {
            RemoteChange.Played -> {
                if (episode.playedState == PlayedState.PLAYED) return false
                podcasts.markPlayed(listOf(episode.id), record = false, at = at)
            }
            RemoteChange.Unplayed -> {
                if (episode.playedState == PlayedState.UNPLAYED && episode.positionMs == 0L) return false
                podcasts.markUnplayed(listOf(episode.id), record = false, at = at)
            }
            is RemoteChange.Progress -> {
                if (change.positionMs <= 0) return false
                episodes.updateProgress(episode.id, change.positionMs, PlayedState.IN_PROGRESS, at)
            }
        }
        return true
    }

    companion object {
        private const val UPLOAD_BATCH = 200

        fun userMessage(e: Throwable): String = when (e) {
            is SyncAuthException -> e.message.orEmpty()
            is ca.gibert.podcastplayer.data.HttpStatusException -> "Server error (HTTP ${e.code})"
            is java.net.UnknownHostException -> "Server not found"
            is java.net.SocketTimeoutException, is java.net.ConnectException -> "Couldn't reach the server"
            is javax.net.ssl.SSLException -> "Secure connection to the server failed"
            is java.io.IOException -> e.message?.takeIf { it.isNotBlank() } ?: "Couldn't reach the server"
            is kotlinx.serialization.SerializationException -> "Unexpected reply from the server"
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}
