package ca.gibert.podcastplayer.adskip

import android.content.Context
import androidx.room.withTransaction
import ca.gibert.podcastplayer.data.HttpStatusException
import ca.gibert.podcastplayer.data.db.AdCatalogEntity
import ca.gibert.podcastplayer.data.db.AdCheckEntity
import ca.gibert.podcastplayer.data.db.AdCheckState
import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.CatalogEntryRow
import ca.gibert.podcastplayer.data.db.DownloadedAdStatus
import ca.gibert.podcastplayer.data.db.EpisodeFingerprintEntity
import ca.gibert.podcastplayer.data.db.EpisodeSegmentEntity
import ca.gibert.podcastplayer.data.db.SegmentSource
import ca.gibert.podcastplayer.data.db.resolve
import ca.gibert.podcastplayer.data.settings.SettingsStore
import ca.gibert.podcastplayer.monitoring.ErrorReports
import io.sentry.ISpan
import io.sentry.Sentry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * Finds and stores the ad segments of episodes:
 * - ad chapters from the feed's chapters file and the audio's ID3 tags;
 * - audio a downloaded episode shares with other episodes of the same podcast.
 */
class AdSkipRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val httpClient: OkHttpClient,
    private val json: Json,
    private val settings: SettingsStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.adSkipDao()

    /** For checks started from the UI, which must not block the main thread. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun segments(episodeId: Long): Flow<List<EpisodeSegmentEntity>> = dao.observeSegments(episodeId)

    /** The mode that applies to an episode: its podcast's, or the global one for Default. */
    suspend fun modeFor(episodeId: Long): AdSkipMode {
        val e = db.episodeDao().get(episodeId) ?: return AdSkipMode.OFF
        return modeForPodcast(e.podcastId)
    }

    suspend fun modeForPodcast(podcastId: Long): AdSkipMode {
        val own = db.podcastDao().getSettings(podcastId)?.adSkipMode ?: AdSkipMode.DEFAULT
        return own.resolve(settings.current().adSkipMode)
    }

    /** The mode that applies to a podcast, following changes to its setting and the global one. */
    fun modeForPodcastFlow(podcastId: Long): Flow<AdSkipMode> =
        combine(db.podcastDao().observeSettings(podcastId), settings.settings) { own, global ->
            (own?.adSkipMode ?: AdSkipMode.DEFAULT).resolve(global.adSkipMode)
        }.distinctUntilChanged()

    /** "Not an ad": never skip this segment, and don't skip the same audio in other episodes. */
    suspend fun reject(segmentId: Long) {
        dao.reject(segmentId)
        updateCatalogFor(segmentId, rejected = true)
    }

    /** Undoes [reject] for one segment. */
    suspend fun restore(segmentId: Long) {
        dao.restore(segmentId)
        updateCatalogFor(segmentId, rejected = false)
    }

    /** Whether the episode's audio has been fingerprinted and compared with other episodes. */
    fun analyzed(episodeId: Long): Flow<Boolean> = dao.observeHasFingerprint(episodeId, Fingerprinter.VERSION)

    /** The episode's check, while it waits, runs or has failed; null when there is none (or it is done). */
    fun analysis(episodeId: Long): Flow<AnalysisStatus?> =
        dao.observeCheck(episodeId).map { it?.let { c -> AnalysisStatus.of(c.state, c.progress, c.error) } }

    /** Every waiting, running and failed check, in display order, from a single query. */
    fun analyses(): Flow<List<AnalysisJob>> =
        dao.observeCheckJobs().map { jobs ->
            jobs.map {
                AnalysisJob(it.episodeId, it.episodeTitle, it.podcastTitle, AnalysisStatus.of(it.state, it.progress, it.error), it.ads)
            }
        }

    /**
     * Checks one downloaded episode, even if the podcast's ad skipping is off. Goes ahead of
     * automatic checks, interrupting a running one (which resumes afterwards).
     */
    fun check(episodeId: Long) {
        scope.launch { request(episodeId, manual = true) }
    }

    /**
     * Queues a check. An episode already waiting or running stays where it is, except that a
     * [manual] request moves an automatic one to the front. A failed check is only retried
     * manually, so an undecodable file isn't tried again on every start.
     */
    suspend fun request(episodeId: Long, manual: Boolean) {
        val queued = db.withTransaction {
            val existing = dao.check(episodeId)
            when {
                existing == null || (manual && existing.state == AdCheckState.FAILED) -> {
                    dao.upsertCheck(
                        AdCheckEntity(episodeId, AdCheckState.WAITING, manual = manual, requestedAt = clock()),
                    )
                    true
                }
                manual && !existing.manual && existing.state != AdCheckState.FAILED -> {
                    // A field update, so a running check's partial fingerprint isn't overwritten.
                    dao.setCheckManual(episodeId)
                    true
                }
                else -> false
            }
        }
        if (queued) {
            clearCancelled(episodeId)
            AdAnalysisWorker.kick(context)
        }
    }

    /** Drops an episode's check; a running one stops at its next progress update. */
    suspend fun cancelCheck(episodeId: Long) {
        cancelled += episodeId
        dao.deleteCheck(episodeId)
    }

    /** Checks cancelled while running, so the runner can stop them; only meaningful in this process. */
    private val cancelled: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    internal fun isCancelled(episodeId: Long) = episodeId in cancelled

    internal fun clearCancelled(episodeId: Long) {
        cancelled -= episodeId
    }

    /** Every downloaded episode with its check state. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun downloadedStatus(): Flow<List<DownloadedAdStatus>> =
        settings.settings.map { it.adSkipMode }.distinctUntilChanged().flatMapLatest { global ->
            dao.observeDownloadedAdStatus(Fingerprinter.VERSION, global.name)
        }

    /** Result of [checkAllDownloaded]: what was queued, and why nothing was if so. */
    data class CheckAllResult(val queued: Int, val podcastsWithSkipping: Int)

    /**
     * Catch-up: queues every unchecked download of the podcasts that skip ads. Run at app start,
     * after each feed refresh and when skipping is turned on. Episodes already in the queue are
     * left as they are, failed ones included (they wait for their Retry button).
     */
    suspend fun checkAllDownloaded(): CheckAllResult {
        val podcasts = dao.adSkippingPodcasts(settings.current().adSkipMode.name)
        var queued = 0
        for (podcastId in podcasts) {
            queued += queueAutomatic(dao.downloadedWithoutFingerprint(podcastId, Fingerprinter.VERSION, MAX_QUEUE))
        }
        // Also starts the runner for checks left from before (say, interrupted ones).
        AdAnalysisWorker.kick(context)
        return CheckAllResult(queued, podcasts.size)
    }

    /** Called after a podcast's setting changes; analyses its existing downloads if skipping is now on. */
    suspend fun onModeChanged(podcastId: Long) {
        if (modeForPodcast(podcastId) == AdSkipMode.OFF) return
        if (queueAutomatic(dao.downloadedWithoutFingerprint(podcastId, Fingerprinter.VERSION, MAX_QUEUE)) > 0) {
            AdAnalysisWorker.kick(context)
        }
    }

    /** Called when an episode finishes downloading. */
    suspend fun onDownloaded(episodeId: Long) {
        if (modeFor(episodeId) != AdSkipMode.OFF) request(episodeId, manual = false)
    }

    /** At app start: replaces the per-episode jobs of earlier builds with the queue. */
    fun migrateLegacyWork() = AdAnalysisWorker.cancelLegacy(context)

    /** Adds automatic checks for [episodeIds] not already queued; returns how many were added. */
    private suspend fun queueAutomatic(episodeIds: List<Long>): Int {
        if (episodeIds.isEmpty()) return 0
        val now = clock()
        val rows = episodeIds.mapIndexed { i, id ->
            // Keeps the given order (newest first) among checks queued together.
            AdCheckEntity(id, AdCheckState.WAITING, manual = false, requestedAt = now + i)
        }
        return dao.insertChecks(rows).count { it != -1L }
    }

    // ---- Chapters ----

    /** Loads ad chapters from the episode's `<podcast:chapters>` file, if it has one. */
    suspend fun loadFeedChapters(episodeId: Long) {
        val episode = db.episodeDao().get(episodeId) ?: return
        val url = episode.chaptersUrl ?: return
        val text = withContext(Dispatchers.IO) {
            httpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) throw HttpStatusException(response.code)
                response.body?.string() ?: ""
            }
        }
        val chapters = withContext(Dispatchers.Default) { ChapterJson.parse(json, text) }
        saveChapters(episodeId, SegmentSource.CHAPTER_FEED, chapters, episode.durationSec?.times(1000))
    }

    /** Stores ad chapters read from the audio's ID3 tags during playback. */
    suspend fun saveId3Chapters(episodeId: Long, chapters: List<Chapter>, durationMs: Long?) =
        saveChapters(episodeId, SegmentSource.CHAPTER_ID3, chapters, durationMs)

    private suspend fun saveChapters(episodeId: Long, source: SegmentSource, chapters: List<Chapter>, durationMs: Long?) {
        val ranges = AdChapters.adRanges(chapters, durationMs)
        db.withTransaction {
            val rejected = dao.segmentsFrom(episodeId, source).filter { it.rejected }
            dao.deleteSegments(episodeId, source)
            dao.insertSegments(
                ranges.map { r ->
                    EpisodeSegmentEntity(
                        episodeId = episodeId,
                        startMs = r.startMs,
                        endMs = r.endMs,
                        source = source,
                        label = r.label,
                        rejected = rejected.any { it.startMs == r.startMs && it.endMs == r.endMs },
                    )
                },
            )
        }
    }

    // ---- Repeated audio ----

    /**
     * Fingerprints a downloaded episode, compares it with the podcast's other recent
     * fingerprints and stores the shared stretches as segments on both episodes.
     * Returns false when there was nothing to analyse (not downloaded, turned off).
     */
    suspend fun analyze(
        episodeId: Long,
        force: Boolean = false,
        isStopped: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
        trace: ISpan? = null,
    ): Boolean {
        val item = db.episodeDao().getWithPodcast(episodeId) ?: return false
        if (!force && modeFor(episodeId) == AdSkipMode.OFF) return false
        val podcastId = item.podcast.id

        // Chapters are cheap; fetch them too so downloaded episodes are ready offline.
        if (item.episode.chaptersUrl != null) {
            try {
                trace.child("ad_check.chapters") { loadFeedChapters(episodeId) }
            } catch (e: IOException) {
                // Offline or a broken chapters link: the audio analysis still runs.
            } catch (e: kotlinx.serialization.SerializationException) {
                // Not a chapters file.
            }
        }

        val existing = dao.fingerprint(episodeId)?.takeIf { it.version == Fingerprinter.VERSION }
        val hashes = if (existing != null) {
            Fingerprinter.fromBytes(existing.hashes)
        } else {
            val path = item.download?.takeIf { item.isDownloaded }?.localPath ?: return false
            if (!File(path).exists()) return false
            val fresh = trace.child("ad_check.decode") { fingerprint(episodeId, File(path), isStopped, onProgress) }
            dao.upsertFingerprint(
                EpisodeFingerprintEntity(
                    episodeId = episodeId,
                    podcastId = podcastId,
                    version = Fingerprinter.VERSION,
                    hashes = Fingerprinter.toBytes(fresh),
                    createdAt = clock(),
                ),
            )
            fresh
        }
        onProgress(1f)
        dao.saveCheckPartial(episodeId, null, null)
        val minFrames = minFramesFor(podcastId)
        if (hashes.size < minFrames) return true
        val now = clock()
        val mine = mutableListOf<Span>()

        // 1. Known ads from the catalog, found in any podcast.
        val fromCatalog = trace.child("ad_check.match_catalog") {
            matchCatalog(hashes, catalogMinFrames(minFrames), now, isStopped)
        }
        mine += fromCatalog

        // 2. Audio shared with this podcast's other recent episodes; marked on both sides.
        // Repeats down to [shortFrames] are found too, but only count when they sit in an ad
        // break (next to an ad), so a 15 s spot between two longer ones isn't left playing.
        val shortFrames = minOf(minFrames, NEIGHBOUR_MIN_FRAMES)
        val shared = mutableListOf<SharedAudio>()
        val others = dao.recentFingerprinted(podcastId, Fingerprinter.VERSION, episodeId, COMPARE_WITH)
        trace.child("ad_check.match_repeats") {
            for (otherId in others) {
                if (isStopped()) return true
                val other = dao.fingerprint(otherId) ?: continue
                val otherHashes = Fingerprinter.fromBytes(other.hashes)
                val maxFrames = minOf(MAX_FRAMES, minOf(hashes.size, otherHashes.size) / 2)
                if (maxFrames < minFrames) continue
                val matches = withContext(Dispatchers.Default) {
                    RepeatMatcher.find(hashes, otherHashes, shortFrames, maxFrames)
                }
                if (matches.isEmpty()) continue
                val otherSegments = dao.segmentsFrom(otherId, SegmentSource.REPEAT).map { it.toSpan() }
                for (m in matches) {
                    val there = Span(Fingerprinter.timeMs(m.bStart), Fingerprinter.timeMs(m.bEnd))
                    // Audio the user already rejected in the other episode stays rejected here.
                    val rejected = SegmentMath.coversRejected(otherSegments, there)
                    val here = Span(Fingerprinter.timeMs(m.aStart), Fingerprinter.timeMs(m.aEnd), rejected)
                    shared += SharedAudio(otherId, here, there.copy(rejected = rejected), short = m.length < minFrames)
                }
            }
        }
        // Ads already known in this episode (earlier checks, chapters) anchor short repeats too.
        val anchors = fromCatalog + shared.filter { !it.short }.map { it.here } +
            dao.segments(episodeId).filter { !it.rejected }.map { it.toSpan() }
        val shortKept = SegmentMath.nextToAds(shared.filter { it.short && !it.here.rejected }.map { it.here }, anchors).toSet()
        val counted = shared.filter { !it.short || it.here in shortKept }
        val pairwise = counted.map { it.here }
        val theirRepeats = counted.groupBy({ it.otherId }, { it.there })
        mine += pairwise
        storeAllRepeats(theirRepeats + (episodeId to mine))

        // 3. New ads go into the catalog: repeats and ad chapters it doesn't know yet.
        val chapterAds = dao.segments(episodeId).filter { it.source != SegmentSource.REPEAT && !it.rejected }
            .map { it.toSpan() }
        val known = fromCatalog
        val added = mutableListOf<NewAd>()
        // Each ad gets its own entry: back-to-back ads are kept apart, and the parts of a break
        // the catalog already knows are left out, so a new ad next to a known one is still added.
        for (ad in SegmentMath.mergeSame(pairwise.filter { !it.rejected } + chapterAds)) {
            for (piece in SegmentMath.subtract(ad, known)) {
                addToCatalog(hashes, piece, catalogMinFrames(minFrames), rejected = false, podcastId = podcastId, now = now)
                    ?.let(added::add)
            }
        }

        // 4. Episodes checked earlier, of any podcast, may contain the new ads too. Their
        // fingerprints are stored, so this needs no decoding.
        trace.child("ad_check.search_downloads") { searchDownloadsFor(added, exclude = episodeId, isStopped = isStopped) }

        dao.pruneFingerprints(podcastId, Fingerprinter.VERSION, KEEP_FINGERPRINTS)
        dao.pruneCatalog(Fingerprinter.VERSION, now - CATALOG_EXPIRY_MS)
        dao.capCatalog(CATALOG_MAX_ENTRIES)
        return true
    }

    /**
     * Decodes and fingerprints the file, resuming from the check's saved partial fingerprint when
     * it was made from this same file, and saving a new one as it goes.
     */
    private suspend fun fingerprint(
        episodeId: Long,
        file: File,
        isStopped: () -> Boolean,
        onProgress: (Float) -> Unit,
    ): IntArray {
        val size = file.length()
        val resume = dao.check(episodeId)
            ?.takeIf { it.partialFileSize == size }
            ?.partialHashes
            ?.let(Fingerprinter::fromBytes)
        if (resume != null) Sentry.addBreadcrumb("Ad check resumes at hash ${resume.size}")
        val decode: suspend (IntArray?) -> IntArray = { from ->
            withContext(Dispatchers.Default) {
                PcmDecoder.fingerprint(file.path, isStopped, onProgress, from) { partial ->
                    // Also runs while the worker is being stopped: that's when it matters most.
                    withContext(NonCancellable) { dao.saveCheckPartial(episodeId, Fingerprinter.toBytes(partial), size) }
                }
            }
        }
        if (resume == null) return decode(null)
        return try {
            decode(resume)
        } catch (e: IOException) {
            // Some codecs reject the audio right after the seek to the resume point. Starting
            // over costs a full decode but gets the check done.
            Sentry.addBreadcrumb("Ad check resume failed (${e.cause?.message ?: e.message}); starting over")
            dao.saveCheckPartial(episodeId, null, null)
            decode(null)
        }
    }

    // ---- Ad catalog ----

    /** Spans of the episode with [hashes] that match catalog entries; rejected entries give rejected spans. */
    private suspend fun matchCatalog(hashes: IntArray, minFrames: Int, now: Long, isStopped: () -> Boolean): List<Span> {
        val catalog = dao.catalog(Fingerprinter.VERSION)
        if (catalog.isEmpty()) return emptyList()
        val found = mutableListOf<Span>()
        val seen = mutableListOf<Long>()
        withContext(Dispatchers.Default) {
            val index = RepeatMatcher.Index(hashes)
            for (entry in catalog) {
                if (isStopped()) break
                val ad = Fingerprinter.fromBytes(entry.hashes)
                // Short entries, from podcasts set to a lower minimum, only apply where it is as low.
                if (ad.size < minFrames) continue
                val matches = RepeatMatcher.find(ad, index, minFrames, ad.size)
                if (matches.isEmpty()) continue
                seen += entry.id
                for (m in matches) {
                    found += Span(Fingerprinter.timeMs(m.bStart), Fingerprinter.timeMs(m.bEnd), entry.rejected)
                }
            }
        }
        if (seen.isNotEmpty()) dao.touchCatalog(seen, now)
        return found
    }

    /**
     * Stores the hashes of [span] (in the episode with [hashes]) as a catalog entry, if it is at
     * least [minFrames] (see [catalogMinFrames]) long.
     */
    private suspend fun addToCatalog(
        hashes: IntArray,
        span: Span,
        minFrames: Int,
        rejected: Boolean,
        podcastId: Long?,
        now: Long,
    ): NewAd? {
        val from = Fingerprinter.indexAt(span.startMs).coerceIn(0, hashes.size)
        val to = Fingerprinter.indexAt(span.endMs).coerceIn(from, hashes.size)
        if (to - from < minFrames || to - from > MAX_FRAMES) return null
        val slice = hashes.copyOfRange(from, to)
        val id = dao.insertCatalog(
            AdCatalogEntity(
                version = Fingerprinter.VERSION,
                hashes = Fingerprinter.toBytes(slice),
                lengthMs = span.lengthMs,
                rejected = rejected,
                sourcePodcastId = podcastId,
                firstSeenAt = now,
                lastSeenAt = now,
                matchCount = 1,
            ),
        )
        return NewAd(id, slice, rejected)
    }

    /** Audio this episode shares with [otherId]: [here] in this one, [there] in that one. */
    private class SharedAudio(val otherId: Long, val here: Span, val there: Span, val short: Boolean)

    /** A catalog entry just added, with its hashes decoded. */
    private class NewAd(val id: Long, val hashes: IntArray, val rejected: Boolean)

    /**
     * Searches downloaded, unplayed, already-fingerprinted episodes (except [exclude]) for [ads]
     * and stores what is found. Stored fingerprints only, so it is quick.
     */
    private suspend fun searchDownloadsFor(ads: List<NewAd>, exclude: Long, isStopped: () -> Boolean = { false }) {
        if (ads.isEmpty()) return
        val seen = mutableSetOf<Long>()
        val found = mutableMapOf<Long, List<Span>>()
        val minFrames = mutableMapOf<Long, Int>()
        for (episodeId in dao.searchableEpisodes(Fingerprinter.VERSION, exclude)) {
            if (isStopped()) break
            val fingerprint = dao.fingerprint(episodeId) ?: continue
            val min = minFrames.getOrPut(fingerprint.podcastId) { catalogMinFrames(minFramesFor(fingerprint.podcastId)) }
            found[episodeId] = withContext(Dispatchers.Default) {
                val index = RepeatMatcher.Index(Fingerprinter.fromBytes(fingerprint.hashes))
                ads.filter { it.hashes.size >= min }.flatMap { ad ->
                    RepeatMatcher.find(ad.hashes, index, min, ad.hashes.size)
                        .map { m ->
                            seen += ad.id
                            Span(Fingerprinter.timeMs(m.bStart), Fingerprinter.timeMs(m.bEnd), ad.rejected)
                        }
                }
            }
        }
        storeAllRepeats(found)
        if (seen.isNotEmpty()) dao.touchCatalog(seen.toList(), clock())
    }

    /**
     * Merges catalog entries from a backup. The same ad (half or more of its audio matching an
     * entry already here) updates that entry: rejected if either is, the later last-heard time and
     * the larger match count. New ads are added with their dates, unless already expired or from
     * another fingerprint version, and then searched for in the downloads. Nothing is deleted.
     * Returns how many entries were added.
     */
    suspend fun mergeCatalog(incoming: List<AdCatalogEntity>): Int {
        val now = clock()
        val existing = dao.catalog(Fingerprinter.VERSION)
            .map { it to Fingerprinter.fromBytes(it.hashes) }
            .toMutableList()
        val added = mutableListOf<NewAd>()
        for (entry in incoming) {
            if (entry.version != Fingerprinter.VERSION || entry.lastSeenAt < now - CATALOG_EXPIRY_MS) continue
            val ad = Fingerprinter.fromBytes(entry.hashes)
            if (ad.size < LOWEST_MIN_FRAMES) continue
            val same = withContext(Dispatchers.Default) {
                val index = RepeatMatcher.Index(ad)
                existing.firstOrNull { (_, hashes) ->
                    val min = minOf(CATALOG_MIN_FRAMES, hashes.size, ad.size)
                    val matched = RepeatMatcher.find(hashes, index, min, hashes.size).sumOf { it.length }
                    matched * 2 >= minOf(hashes.size, ad.size)
                }
            }
            if (same != null) {
                val (here, _) = same
                dao.updateCatalogEntry(
                    here.id,
                    rejected = here.rejected || entry.rejected,
                    lastSeenAt = maxOf(here.lastSeenAt, entry.lastSeenAt),
                    matchCount = maxOf(here.matchCount, entry.matchCount),
                )
            } else {
                val id = dao.insertCatalog(
                    AdCatalogEntity(
                        version = entry.version,
                        hashes = entry.hashes,
                        lengthMs = entry.lengthMs,
                        rejected = entry.rejected,
                        sourcePodcastId = null,
                        firstSeenAt = entry.firstSeenAt,
                        lastSeenAt = entry.lastSeenAt,
                        matchCount = entry.matchCount,
                    ),
                )
                val stored = AdCatalogEntity(
                    id, entry.version, entry.hashes, entry.lengthMs, entry.rejected, null,
                    entry.firstSeenAt, entry.lastSeenAt, entry.matchCount,
                )
                existing += stored to ad
                added += NewAd(id, ad, entry.rejected)
            }
        }
        dao.capCatalog(CATALOG_MAX_ENTRIES)
        searchDownloadsFor(added, exclude = -1)
        return added.size
    }

    /**
     * Catalog entries for a backup: every "Not an ad" entry, then known ads most recently heard
     * first until [BACKUP_CATALOG_BYTES] of fingerprints.
     */
    suspend fun catalogForBackup(): List<AdCatalogEntity> {
        val all = dao.catalog(Fingerprinter.VERSION)
        val out = all.filter { it.rejected }.toMutableList()
        var bytes = out.sumOf { it.hashes.size.toLong() }
        for (e in all.filter { !it.rejected }.sortedByDescending { it.lastSeenAt }) {
            if (bytes + e.hashes.size > BACKUP_CATALOG_BYTES) break
            out += e
            bytes += e.hashes.size
        }
        return out
    }

    /**
     * Carries a "Not an ad" (or a restore) into the catalog: entries for the same audio are
     * marked, so it is treated the same in every podcast. A rejected stretch the catalog doesn't
     * have yet is added as a rejected entry. Needs the episode's fingerprint.
     */
    private suspend fun updateCatalogFor(segmentId: Long, rejected: Boolean) {
        val segment = dao.segment(segmentId) ?: return
        val fingerprint = dao.fingerprint(segment.episodeId)?.takeIf { it.version == Fingerprinter.VERSION } ?: return
        val hashes = Fingerprinter.fromBytes(fingerprint.hashes)
        val span = Span(segment.startMs, segment.endMs)
        val from = Fingerprinter.indexAt(span.startMs).coerceIn(0, hashes.size)
        val to = Fingerprinter.indexAt(span.endMs).coerceIn(from, hashes.size)
        val minFrames = catalogMinFrames(minFramesFor(fingerprint.podcastId))
        if (to - from < minFrames) return
        val slice = hashes.copyOfRange(from, to)
        // Where each entry's audio is in the segment, in the entry's own hashes.
        val catalog = dao.catalog(Fingerprinter.VERSION)
        val covers = withContext(Dispatchers.Default) {
            val index = RepeatMatcher.Index(slice)
            catalog.mapNotNull { entry ->
                val ad = Fingerprinter.fromBytes(entry.hashes)
                val matches = RepeatMatcher.find(ad, index, minOf(minFrames, ad.size, slice.size), ad.size)
                if (matches.isEmpty()) null else Triple(entry, ad, matches.map { Span(it.aStart.toLong(), it.aEnd.toLong()) })
            }
        }
        // Audio now in the new state, for other downloads to follow.
        val changed = mutableListOf<NewAd>()
        var known = false
        db.withTransaction {
            for ((entry, ad, cover) in covers) {
                // Only the part of an entry inside the segment changes. An entry can be several
                // back-to-back ads (or an intro and the ad after it): rejecting the intro must not
                // reject the ad, nor restoring the ad start skipping the intro.
                val (inside, outside) = SegmentMath.splitByCover(ad.size.toLong(), cover, minFrames.toLong())
                if (inside.isNotEmpty()) known = true
                if (entry.rejected == rejected || inside.isEmpty()) continue
                if (outside.isEmpty()) {
                    dao.setCatalogRejected(listOf(entry.id), rejected)
                    changed += NewAd(entry.id, ad, rejected)
                    continue
                }
                Sentry.addBreadcrumb(
                    "Catalog entry ${entry.id} split: ${inside.size} piece(s) now rejected=$rejected, ${outside.size} kept",
                    "ad_catalog",
                )
                dao.deleteCatalogEntries(listOf(entry.id))
                for (piece in outside) insertCatalogPiece(entry, ad, piece, entry.rejected)
                for (piece in inside) changed += insertCatalogPiece(entry, ad, piece, rejected)
            }
        }
        if (rejected && !known) {
            addToCatalog(hashes, span, minFrames, rejected = true, podcastId = fingerprint.podcastId, now = clock())
                ?.let(changed::add)
        }
        // Other downloads with the same audio stop skipping it too.
        if (rejected && changed.isNotEmpty()) searchDownloadsFor(changed, exclude = segment.episodeId)
    }

    /** Stores the hashes [piece] (indexes into [ad]) of a split [entry] as an entry of its own. */
    private suspend fun insertCatalogPiece(entry: AdCatalogEntity, ad: IntArray, piece: Span, rejected: Boolean): NewAd {
        val slice = ad.copyOfRange(piece.startMs.toInt(), piece.endMs.toInt())
        val id = dao.insertCatalog(
            AdCatalogEntity(
                version = entry.version,
                hashes = Fingerprinter.toBytes(slice),
                lengthMs = slice.size.toLong() * Fingerprinter.HOP_MS,
                rejected = rejected,
                sourcePodcastId = entry.sourcePodcastId,
                firstSeenAt = entry.firstSeenAt,
                lastSeenAt = entry.lastSeenAt,
                matchCount = entry.matchCount,
            ),
        )
        return NewAd(id, slice, rejected)
    }

    /** Known ads and known not-ads in the catalog. */
    fun catalogCounts(): Flow<Pair<Int, Int>> =
        combine(
            dao.observeCatalogCount(Fingerprinter.VERSION, rejected = false),
            dao.observeCatalogCount(Fingerprinter.VERSION, rejected = true),
        ) { ads, notAds -> ads to notAds }

    suspend fun clearCatalog() = dao.clearCatalog()

    // ---- Known ads screen ----

    /** Where a catalog entry's audio is in an episode with a stored fingerprint. */
    data class CatalogUse(
        val episodeId: Long,
        val episodeTitle: String,
        val podcastTitle: String,
        val startMs: Long,
        val endMs: Long,
    )

    /**
     * A search of every stored fingerprint for every catalog entry. [uses] has the entries found
     * somewhere; [searched] are all the entries that were looked for, so an entry in [searched]
     * but not in [uses] is in no stored episode.
     */
    data class CatalogScan(
        val progress: Float,
        val done: Boolean,
        val episodes: Int = 0,
        val searched: Set<Long> = emptySet(),
        val uses: Map<Long, List<CatalogUse>> = emptyMap(),
        val error: String? = null,
    )

    private val _catalogScan = MutableStateFlow<CatalogScan?>(null)

    /** The latest [scanCatalog], kept while the app runs so it survives leaving the screen. */
    val catalogScan: StateFlow<CatalogScan?> = _catalogScan.asStateFlow()
    private var scanJob: Job? = null

    fun catalogEntries(): Flow<List<CatalogEntryRow>> = dao.observeCatalogEntries(Fingerprinter.VERSION)

    /**
     * Looks for every catalog entry in every episode with a stored fingerprint, including episodes
     * whose download is gone. Stored fingerprints only, no decoding.
     */
    fun scanCatalog() {
        scanJob?.cancel()
        _catalogScan.value = CatalogScan(progress = 0f, done = false)
        scanJob = scope.launch {
            val tx = Sentry.startTransaction("ad_catalog.scan", "ad_catalog.scan")
            try {
                _catalogScan.value = findCatalogUses { p -> _catalogScan.value = _catalogScan.value?.copy(progress = p) }
                Sentry.addBreadcrumb(
                    "Catalog scan: ${_catalogScan.value?.searched?.size} entries in ${_catalogScan.value?.episodes} episodes, " +
                        "${_catalogScan.value?.uses?.size} found",
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "ad_catalog")
                _catalogScan.value = CatalogScan(progress = 0f, done = true, error = e.message ?: e.javaClass.simpleName)
            } finally {
                tx.finish()
            }
        }
    }

    fun cancelCatalogScan() {
        scanJob?.cancel()
        _catalogScan.value = null
    }

    private suspend fun findCatalogUses(onProgress: (Float) -> Unit): CatalogScan {
        val catalog = dao.catalog(Fingerprinter.VERSION).map { it.id to Fingerprinter.fromBytes(it.hashes) }
        val episodes = dao.fingerprintedEpisodes(Fingerprinter.VERSION)
        val found = mutableMapOf<Long, MutableList<Triple<Long, Long, Long>>>()
        val minFrames = mutableMapOf<Long, Int>()
        for ((k, episodeId) in episodes.withIndex()) {
            coroutineContext.ensureActive()
            val fingerprint = dao.fingerprint(episodeId) ?: continue
            val min = minFrames.getOrPut(fingerprint.podcastId) { catalogMinFrames(minFramesFor(fingerprint.podcastId)) }
            withContext(Dispatchers.Default) {
                // The same search as a check's, so what is found here is what a check finds.
                val index = RepeatMatcher.Index(Fingerprinter.fromBytes(fingerprint.hashes))
                for ((id, ad) in catalog) {
                    ensureActive()
                    if (ad.size < min) continue
                    for (m in RepeatMatcher.find(ad, index, min, ad.size)) {
                        found.getOrPut(id) { mutableListOf() } +=
                            Triple(episodeId, Fingerprinter.timeMs(m.bStart), Fingerprinter.timeMs(m.bEnd))
                    }
                }
            }
            onProgress((k + 1f) / episodes.size)
        }
        val titles = found.values.flatten().map { it.first }.distinct()
            .chunked(500).flatMap { dao.episodeTitles(it) }.associateBy { it.episodeId }
        val uses = found.mapValues { (_, hits) ->
            hits.map { (episodeId, start, end) ->
                val t = titles[episodeId]
                CatalogUse(episodeId, t?.episodeTitle ?: "Episode $episodeId", t?.podcastTitle ?: "", start, end)
            }
        }
        return CatalogScan(1f, done = true, episodes = episodes.size, searched = catalog.map { it.first }.toSet(), uses = uses)
    }

    /**
     * Makes a catalog entry an ad or not one, and the episodes where it was found ([uses]) follow:
     * the segments there skip, or stop skipping, that audio.
     */
    suspend fun setCatalogEntryRejected(id: Long, rejected: Boolean, uses: List<CatalogUse>) {
        Sentry.addBreadcrumb("Catalog entry $id set to ${if (rejected) "not an ad" else "ad"} in ${uses.size} places", "ad_catalog")
        db.withTransaction {
            dao.setCatalogRejected(listOf(id), rejected)
            applyToSegments(uses, rejected)
        }
    }

    /**
     * Forgets catalog entries. A "not an ad" entry was keeping its audio from being skipped, so
     * the episodes where it was found ([uses]) skip that audio again; segments of a forgotten ad
     * stay (each can be marked "Not an ad" in its episode).
     */
    suspend fun deleteCatalogEntries(entries: List<CatalogEntryRow>, uses: Map<Long, List<CatalogUse>>) {
        if (entries.isEmpty()) return
        Sentry.addBreadcrumb("Deleted ${entries.size} catalog entries", "ad_catalog")
        db.withTransaction {
            entries.map { it.id }.chunked(500).forEach { dao.deleteCatalogEntries(it) }
            applyToSegments(entries.filter { it.rejected }.flatMap { uses[it.id].orEmpty() }, rejected = false)
        }
        _catalogScan.value = _catalogScan.value?.let { s ->
            val ids = entries.map { it.id }.toSet()
            s.copy(searched = s.searched - ids, uses = s.uses - ids)
        }
    }

    /**
     * Sets the audio at [uses] to [rejected] in its episodes. A segment that only partly covers a
     * use is cut: the part inside the use changes, the rest keeps its state, so making the ad in
     * the middle of a rejected stretch an ad again doesn't start skipping the intro next to it.
     * An ad with no segment at all gets a new one.
     */
    private suspend fun applyToSegments(uses: List<CatalogUse>, rejected: Boolean) {
        for ((episodeId, here) in uses.groupBy { it.episodeId }) {
            for (u in here) {
                val span = Span(u.startMs, u.endMs)
                val hits = dao.segments(episodeId).filter { SegmentMath.overlapMs(it.toSpan(), span) > 0 }
                val mostly = hits.filter { SegmentMath.overlapMs(it.toSpan(), span) * 2 >= minOf(span.lengthMs, it.endMs - it.startMs) }
                for (s in mostly.filter { it.rejected != rejected }) {
                    val inside = Span(maxOf(s.startMs, span.startMs), minOf(s.endMs, span.endMs))
                    val outside = SegmentMath.subtract(s.toSpan(), listOf(span)).filter { it.lengthMs >= MIN_PIECE_MS }
                    dao.deleteSegment(s.id)
                    dao.insertSegments(
                        outside.map { s.copy(id = 0, startMs = it.startMs, endMs = it.endMs) } +
                            s.copy(id = 0, startMs = inside.startMs, endMs = inside.endMs, rejected = rejected),
                    )
                }
                if (!rejected && mostly.isEmpty()) {
                    dao.insertSegments(
                        listOf(
                            EpisodeSegmentEntity(
                                episodeId = episodeId,
                                startMs = span.startMs,
                                endMs = span.endMs,
                                source = SegmentSource.REPEAT,
                            ),
                        ),
                    )
                }
            }
        }
    }

    /**
     * Stores repeats for many episodes in one transaction. Every write to the segments table makes
     * the open segment flows (player, playback service, episode screen) query again, so writing
     * episode by episode re-ran those queries once per episode.
     */
    private suspend fun storeAllRepeats(byEpisode: Map<Long, List<Span>>) {
        val writes = byEpisode.filterValues { it.isNotEmpty() }
        if (writes.isEmpty()) return
        db.withTransaction { writes.forEach { (id, spans) -> storeRepeats(id, spans) } }
    }

    private suspend fun storeRepeats(episodeId: Long, incoming: List<Span>) {
        if (incoming.isEmpty()) return
        db.withTransaction {
            val existing = dao.segmentsFrom(episodeId, SegmentSource.REPEAT).map { it.toSpan() }
            val combined = SegmentMath.combine(existing, incoming)
            dao.deleteSegments(episodeId, SegmentSource.REPEAT)
            dao.insertSegments(
                combined.map {
                    EpisodeSegmentEntity(
                        episodeId = episodeId,
                        startMs = it.startMs,
                        endMs = it.endMs,
                        source = SegmentSource.REPEAT,
                        rejected = it.rejected,
                    )
                },
            )
        }
    }

    private fun EpisodeSegmentEntity.toSpan() = Span(startMs, endMs, rejected)

    /** The podcast's shortest repeat that counts as an ad, in hashes. */
    private suspend fun minFramesFor(podcastId: Long): Int =
        minRepeatMs(db.podcastDao().getSettings(podcastId)?.minAdSec) / Fingerprinter.HOP_MS

    companion object {
        /** By default, repeats shorter than this are jingles and stingers, not ads. */
        const val MIN_REPEAT_MS = 20_000
        const val MAX_REPEAT_MS = 10 * 60_000
        val MAX_FRAMES = MAX_REPEAT_MS / Fingerprinter.HOP_MS

        /** The shortest ad, in seconds, a podcast can set instead of [MIN_REPEAT_MS]. */
        val MIN_AD_SEC_RANGE = 5..300
        private val LOWEST_MIN_FRAMES = MIN_AD_SEC_RANGE.first * 1000 / Fingerprinter.HOP_MS

        /** A podcast's shortest ad, in ms, from its setting (null or out of range: the default). */
        fun minRepeatMs(minAdSec: Int?): Int =
            minAdSec?.takeIf { it in MIN_AD_SEC_RANGE }?.times(1000) ?: MIN_REPEAT_MS

        /**
         * The shortest catalog entry, and the least of one that must match, for a podcast whose
         * shortest ad is [minFrames]: [CATALOG_MIN_FRAMES], or less when the podcast allows
         * shorter ads. Entries that short only come from, and only apply to, such podcasts, so
         * the shared catalog is unchanged for every other one.
         */
        fun catalogMinFrames(minFrames: Int): Int = minOf(CATALOG_MIN_FRAMES, minFrames)

        /**
         * Repeats shorter than a podcast's shortest ad, down to this, still count when they are
         * right next to an ad: short spots in a break of several ads.
         */
        const val NEIGHBOUR_MIN_MS = 10_000
        val NEIGHBOUR_MIN_FRAMES = NEIGHBOUR_MIN_MS / Fingerprinter.HOP_MS

        /** How many of the podcast's other episodes a new one is compared with. */
        const val COMPARE_WITH = 12

        /** Fingerprints kept per podcast for episodes no longer downloaded. */
        const val KEEP_FINGERPRINTS = 15

        /** Shortest catalog entry, and the least of an entry that must match (15 s). */
        val CATALOG_MIN_FRAMES = 15_000 / Fingerprinter.HOP_MS

        /** Ads not heard for this long are dropped from the catalog: campaigns end. */
        const val CATALOG_EXPIRY_MS = 90L * 24 * 60 * 60 * 1000
        const val CATALOG_MAX_ENTRIES = 2_000

        /** Budget for known ads in the backup file (raw fingerprint bytes, before Base64). */
        const val BACKUP_CATALOG_BYTES = 2_000_000L

        /** Bits of a cut segment shorter than this are dropped. */
        private const val MIN_PIECE_MS = 1_000L

        /** Most downloads of one podcast queued at once. */
        const val MAX_QUEUE = 100
    }
}

/** Where an episode's ad analysis stands. [progress] is 0..1 while running, null when unknown. */
data class AnalysisStatus(val state: State, val progress: Float? = null, val error: String? = null) {
    /** In display order. */
    enum class State { RUNNING, WAITING, FAILED, DONE }

    companion object {
        fun of(state: AdCheckState, progress: Float, error: String?): AnalysisStatus = when (state) {
            AdCheckState.RUNNING -> AnalysisStatus(State.RUNNING, progress)
            AdCheckState.WAITING -> AnalysisStatus(State.WAITING, progress.takeIf { it > 0f })
            AdCheckState.FAILED -> AnalysisStatus(State.FAILED, error = error ?: "Analysis failed")
        }
    }
}

/** An episode's analysis for the Ad detection screen; [adsFound] counts segments not rejected. */
data class AnalysisJob(
    val episodeId: Long,
    val episodeTitle: String,
    val podcastTitle: String,
    val status: AnalysisStatus,
    val adsFound: Int,
)
