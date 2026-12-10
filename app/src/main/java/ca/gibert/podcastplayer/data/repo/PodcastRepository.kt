package ca.gibert.podcastplayer.data.repo

import androidx.room.withTransaction
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.AutoAddMode
import ca.gibert.podcastplayer.data.db.EpisodeEntity
import ca.gibert.podcastplayer.data.db.EpisodeSort
import ca.gibert.podcastplayer.data.db.EpisodeWithPodcast
import ca.gibert.podcastplayer.data.db.PodcastEntity
import ca.gibert.podcastplayer.data.db.PodcastSettingsEntity
import ca.gibert.podcastplayer.data.db.PodcastWithCounts
import ca.gibert.podcastplayer.data.feed.FeedFetcher
import ca.gibert.podcastplayer.data.feed.FeedUrls
import ca.gibert.podcastplayer.data.feed.FetchResult
import ca.gibert.podcastplayer.data.feed.Opml
import ca.gibert.podcastplayer.data.feed.OpmlEntry
import ca.gibert.podcastplayer.data.feed.ParsedEpisode
import ca.gibert.podcastplayer.data.feed.ParsedFeed
import ca.gibert.podcastplayer.data.settings.SettingsStore
import ca.gibert.podcastplayer.download.Downloads
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.notifications.NewEpisodeNotice
import ca.gibert.podcastplayer.notifications.Notifier
import ca.gibert.podcastplayer.sync.SyncRecorder
import io.sentry.Sentry
import io.sentry.SentryLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

data class RefreshSummary(val refreshed: Int, val failed: Int, val newEpisodes: Int)

data class OpmlImportFailure(val entry: OpmlEntry, val reason: String)

/** [skipped] are raw xmlUrl values that weren't usable feed URLs and so were never attempted. */
data class OpmlImportResult(val imported: Int, val failed: List<OpmlImportFailure>, val skipped: List<String>)

class PodcastRepository(
    private val db: AppDatabase,
    private val fetcher: FeedFetcher,
    private val queue: QueueRepository,
    private val downloads: Downloads,
    private val notifier: Notifier,
    private val settings: SettingsStore,
    private val newXmlParser: () -> XmlPullParser,
    /** Records changes for the optional sync service; null when sync isn't wired (tests). */
    private val syncRecorder: SyncRecorder? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val podcasts = db.podcastDao()
    private val episodes = db.episodeDao()

    // ---- Observation ----

    val library: Flow<List<PodcastWithCounts>> = podcasts.observeAllWithCounts()

    fun podcast(id: Long): Flow<PodcastEntity?> = podcasts.observe(id)

    fun podcastSettings(id: Long): Flow<PodcastSettingsEntity> =
        podcasts.observeSettings(id).map { it ?: PodcastSettingsEntity(podcastId = id) }

    fun episodesFor(podcastId: Long): Flow<List<EpisodeWithPodcast>> =
        combine(episodes.observeForPodcast(podcastId), podcastSettings(podcastId)) { list, s ->
            if (s.episodeSort == EpisodeSort.OLDEST_FIRST) list.asReversed() else list
        }

    fun episode(id: Long): Flow<EpisodeWithPodcast?> = episodes.observeWithPodcast(id)

    fun newReleases(days: Int = 14): Flow<List<EpisodeWithPodcast>> =
        episodes.observeNewReleases(clock() - days * DAY_MS)

    val inProgress: Flow<List<EpisodeWithPodcast>> = episodes.observeInProgress()
    val downloaded: Flow<List<EpisodeWithPodcast>> = episodes.observeDownloads()

    fun subscribedIdFor(feedUrl: String): Flow<Long?> = podcasts.observeIdByFeedUrl(feedUrl)

    // ---- Subscriptions ----

    /** Fetches a feed for preview without saving anything. */
    suspend fun preview(feedUrl: String): ParsedFeed =
        fetchFresh(normalizeUrl(feedUrl)).feed

    private suspend fun fetchFresh(url: String): FetchResult.Fetched =
        fetcher.fetch(url) as? FetchResult.Fetched ?: throw java.io.IOException("Feed could not be loaded")

    /**
     * Subscribes (or returns the existing subscription).
     * [record] is false when the change came from the sync service, so it isn't echoed back.
     */
    suspend fun subscribe(feedUrl: String, fallbackTitle: String? = null, record: Boolean = true): Long {
        val url = normalizeUrl(feedUrl)
        podcasts.getByFeedUrl(url)?.let { return it.id }
        val fetched = fetchFresh(url)
        val feed = fetched.feed
        val now = clock()
        var inserted = false
        return db.withTransaction {
            // Another subscribe to the same feed (a second import, sync) may have finished while
            // this one was fetching. Transactions run one at a time, so checking again here is safe.
            podcasts.getByFeedUrl(url)?.let { return@withTransaction it.id }
            inserted = true
            val id = podcasts.insert(
                PodcastEntity(
                    feedUrl = url,
                    title = feed.title.ifBlank { fallbackTitle ?: url },
                    author = feed.author,
                    description = feed.description,
                    artworkUrl = feed.artworkUrl,
                    website = feed.website,
                    subscribedAt = now,
                    lastRefreshedAt = now,
                    etag = fetched.etag,
                    lastModified = fetched.lastModified,
                    latestEpisodeAt = feed.episodes.mapNotNull { it.pubDate }.maxOrNull(),
                ),
            )
            podcasts.upsertSettings(PodcastSettingsEntity(podcastId = id))
            episodes.insertAll(feed.episodes.dedupe().map { it.toEntity(id, now) })
            id
        }.also { if (record && inserted) syncRecorder?.subscribed(url) }
    }

    suspend fun unsubscribe(podcastId: Long, record: Boolean = true) {
        val feedUrl = podcasts.get(podcastId)?.feedUrl
        downloads.deleteAll(episodes.idsForPodcast(podcastId))
        podcasts.delete(podcastId)
        if (record && feedUrl != null) syncRecorder?.unsubscribed(feedUrl)
    }

    /** The subscription for [feedUrl], matching either the URL as given or its normalised form. */
    suspend fun findByFeedUrl(feedUrl: String): PodcastEntity? =
        podcasts.getByFeedUrl(feedUrl) ?: podcasts.getByFeedUrl(normalizeUrl(feedUrl))

    suspend fun updateSettings(settings: PodcastSettingsEntity) = podcasts.upsertSettings(settings)

    // ---- Refresh ----

    /** Refreshes one podcast. Returns ids of genuinely new episodes. */
    suspend fun refresh(podcastId: Long): List<Long> {
        val podcast = podcasts.get(podcastId) ?: return emptyList()
        return when (val result = fetcher.fetch(podcast.feedUrl, podcast.etag, podcast.lastModified)) {
            FetchResult.NotModified -> {
                podcasts.update(podcast.copy(lastRefreshedAt = clock()))
                emptyList()
            }
            is FetchResult.Fetched -> merge(podcast, result)
        }
    }

    private suspend fun merge(podcast: PodcastEntity, result: FetchResult.Fetched): List<Long> {
        val feed = result.feed
        val now = clock()
        return db.withTransaction {
            val knownGuids = episodes.guidsForPodcast(podcast.id).toHashSet()
            val knownUrls = episodes.enclosureUrlsForPodcast(podcast.id).toHashSet()
            val parsed = feed.episodes.dedupe()
            val (existing, fresh) = parsed.partition { it.guid in knownGuids || it.enclosureUrl in knownUrls }

            for (e in existing.filter { it.guid in knownGuids }) {
                episodes.updateMetadata(
                    podcastId = podcast.id,
                    guid = e.guid,
                    title = e.title,
                    description = e.description,
                    durationSec = e.durationSec,
                    enclosureUrl = e.enclosureUrl,
                    enclosureType = e.enclosureType,
                    enclosureLength = e.enclosureLength,
                    imageUrl = e.imageUrl,
                    episodeNumber = e.episodeNumber,
                    seasonNumber = e.seasonNumber,
                    chaptersUrl = e.chaptersUrl,
                    link = e.link,
                )
            }
            val rule = AutoArchive.compile(podcasts.getSettings(podcast.id)?.autoArchiveRegex)
            val freshEntities = fresh.map { e ->
                e.toEntity(podcast.id, now).let { if (AutoArchive.matches(rule, it.title)) it.copy(archived = true) else it }
            }
            val inserted = episodes.insertAll(freshEntities)
            val previousLatest = podcast.latestEpisodeAt ?: 0L
            // Only episodes newer than what we'd already seen count as "new";
            // back-catalogue additions are stored quietly. Auto-archived episodes are
            // never "new", so they aren't notified, queued or downloaded.
            val newIds = freshEntities.zip(inserted)
                .filter { (e, rowId) -> rowId > 0 && !e.archived && e.pubDate > previousLatest }
                .map { it.second }

            podcasts.update(
                podcast.copy(
                    title = feed.title,
                    author = feed.author,
                    description = feed.description,
                    artworkUrl = feed.artworkUrl ?: podcast.artworkUrl,
                    website = feed.website,
                    lastRefreshedAt = now,
                    etag = result.etag,
                    lastModified = result.lastModified,
                    latestEpisodeAt = maxOf(previousLatest, feed.episodes.mapNotNull { it.pubDate }.maxOrNull() ?: 0L)
                        .takeIf { it > 0 },
                ),
            )
            newIds
        }
    }

    /**
     * Refreshes every subscription (4 at a time), then applies per-podcast
     * auto-download / auto-queue rules and posts notifications.
     */
    suspend fun refreshAll(notify: Boolean = true): RefreshSummary = coroutineScope {
        val all = podcasts.getAll()
        val gate = Semaphore(4)
        val results = all.map { p ->
            async {
                gate.withPermit {
                    try {
                        p to refresh(p.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ErrorReports.handled(e, "feed_refresh", url = p.feedUrl)
                        null
                    }
                }
            }
        }.awaitAll()

        val notices = mutableListOf<NewEpisodeNotice>()
        val globalNotify = settings.current().newEpisodeNotifications
        var newCount = 0
        for ((podcast, newIds) in results.filterNotNull()) {
            if (newIds.isEmpty()) continue
            newCount += newIds.size
            handleNewEpisodes(podcast, newIds)
            val s = podcasts.getSettings(podcast.id) ?: PodcastSettingsEntity(podcastId = podcast.id)
            if (notify && globalNotify && s.notifyNewEpisodes) {
                episodes.getAll(newIds).sortedByDescending { it.pubDate }.forEach {
                    notices += NewEpisodeNotice(it.id, podcast.title, it.title)
                }
            }
        }
        notifier.newEpisodes(notices)
        downloads.cleanupPlayed()
        RefreshSummary(
            refreshed = results.count { it != null },
            failed = results.count { it == null },
            newEpisodes = newCount,
        )
    }

    private suspend fun handleNewEpisodes(podcast: PodcastEntity, newIds: List<Long>) {
        val s = podcasts.getSettings(podcast.id) ?: return
        // Newest first so "top" puts the latest episode first.
        val ordered = episodes.getAll(newIds).sortedByDescending { it.pubDate }.map { it.id }
        when (s.autoAddToQueue) {
            AutoAddMode.OFF -> Unit
            AutoAddMode.TOP -> queue.playNext(ordered)
            AutoAddMode.BOTTOM -> queue.playLast(ordered.asReversed())
        }
        if (s.autoDownload) downloads.enqueue(ordered, automatic = true)
    }

    // ---- OPML ----

    /**
     * Imports an OPML file, subscribing to each feed (a few at a time). Reports (done, total).
     * Per-feed failures don't abort the import; they're reported to Sentry and returned.
     */
    suspend fun importOpml(input: InputStream, onProgress: (Int, Int) -> Unit = { _, _ -> }): OpmlImportResult {
        val doc = Opml.parse(input, newXmlParser())
        val entries = doc.entries
        val total = entries.size
        val done = AtomicInteger(0)
        val gate = Semaphore(IMPORT_CONCURRENCY)
        onProgress(0, total)
        val failures = coroutineScope {
            entries.map { entry ->
                async {
                    gate.withPermit {
                        try {
                            subscribe(entry.feedUrl, entry.title)
                            null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ErrorReports.handled(e, "opml_import", url = entry.feedUrl)
                            OpmlImportFailure(entry, e.message ?: e.javaClass.simpleName)
                        } finally {
                            onProgress(done.incrementAndGet(), total)
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        if (doc.skipped.isNotEmpty()) {
            Sentry.captureMessage("OPML import skipped ${doc.skipped.size} unsupported feed URL(s)") { scope ->
                scope.level = SentryLevel.WARNING
                scope.setTag("feature", "opml_import")
                val schemes = doc.skipped.map { it.substringBefore(':', "none").lowercase() }.distinct()
                scope.setTag("skipped_schemes", schemes.joinToString())
            }
        }
        return OpmlImportResult(imported = total - failures.size, failed = failures, skipped = doc.skipped)
    }

    suspend fun exportOpml(): String =
        Opml.write(
            podcasts.getAll().sortedBy { it.title.lowercase() }.map { OpmlEntry(it.title, it.feedUrl) },
            Instant.ofEpochMilli(clock()).toString(),
        )

    // ---- Episode actions ----

    /**
     * [at] is when it was played; sync passes the remote change's time and [record] = false.
     * With "Archive played episodes" on, they're archived too; their downloads are left to the
     * "Delete played downloads" setting rather than deleted the way a manual archive does.
     */
    suspend fun markPlayed(ids: List<Long>, record: Boolean = true, at: Long = clock()) {
        episodes.markPlayed(ids, at)
        if (settings.current().archivePlayed) episodes.setArchived(ids, true)
        queue.removeAll(ids)
        downloads.onPlayed(ids)
        if (record) syncRecorder?.played(ids)
    }

    suspend fun markUnplayed(ids: List<Long>, record: Boolean = true, at: Long = clock()) {
        episodes.markUnplayed(ids, at)
        if (record) syncRecorder?.unplayed(ids)
    }

    suspend fun archive(ids: List<Long>) {
        episodes.setArchived(ids, true)
        queue.removeAll(ids)
        downloads.deleteAll(ids)
    }

    suspend fun unarchive(ids: List<Long>) = episodes.setArchived(ids, false)

    /** Ids of [podcastId]'s unarchived episodes whose title matches [pattern] (none if it's blank or invalid). */
    suspend fun unarchivedMatching(podcastId: Long, pattern: String?): List<Long> {
        val rule = AutoArchive.compile(pattern) ?: return emptyList()
        return episodes.unarchivedForPodcast(podcastId).filter { AutoArchive.matches(rule, it.title) }.map { it.id }
    }

    /** Archives [podcastId]'s existing episodes that match [pattern]. Returns how many were archived. */
    suspend fun archiveMatching(podcastId: Long, pattern: String?): Int {
        val ids = unarchivedMatching(podcastId, pattern)
        if (ids.isNotEmpty()) archive(ids)
        return ids.size
    }

    // ---- Helpers ----

    private fun List<ParsedEpisode>.dedupe(): List<ParsedEpisode> =
        distinctBy { it.guid }.distinctBy { it.enclosureUrl }

    private fun ParsedEpisode.toEntity(podcastId: Long, now: Long) = EpisodeEntity(
        podcastId = podcastId,
        guid = guid,
        title = title,
        description = description,
        pubDate = pubDate ?: now,
        durationSec = durationSec,
        enclosureUrl = enclosureUrl,
        enclosureType = enclosureType,
        enclosureLength = enclosureLength,
        imageUrl = imageUrl,
        episodeNumber = episodeNumber,
        seasonNumber = seasonNumber,
        chaptersUrl = chaptersUrl,
        link = link,
    )

    companion object {
        private const val DAY_MS = 24L * 60 * 60 * 1000

        private const val IMPORT_CONCURRENCY = 4

        /**
         * Normalises a user- or file-supplied feed URL (see [FeedUrls.normalize]). Unusable input is
         * returned trimmed, so fetching it fails with a normal error instead of throwing here.
         */
        fun normalizeUrl(raw: String): String = FeedUrls.normalize(raw) ?: raw.trim()
    }
}
