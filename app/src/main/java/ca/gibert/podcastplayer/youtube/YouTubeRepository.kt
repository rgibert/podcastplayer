package ca.gibert.podcastplayer.youtube

import androidx.room.withTransaction
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.db.EpisodeEntity
import ca.gibert.podcastplayer.data.db.PodcastSettingsEntity
import ca.gibert.podcastplayer.data.db.YouTubeLinkSource
import ca.gibert.podcastplayer.monitoring.ErrorReports
import io.sentry.Sentry
import io.sentry.SpanStatus
import io.sentry.TransactionOptions
import kotlinx.coroutines.CancellationException

/** What setting a podcast's channel did. */
sealed interface ChannelResult {
    /** Saved; [linked] episodes were matched to its videos. */
    data class Saved(val title: String, val linked: Int) : ChannelResult

    /** Turned off; its matches were removed. */
    data object Cleared : ChannelResult

    /** Nothing saved: [message] says why. */
    data class Invalid(val message: String) : ChannelResult
}

/**
 * Links episodes to YouTube videos and loads their comments.
 *
 * An episode's video comes from (in this order) a link the user pasted, the feed's `<link>`, or a
 * match from the podcast's YouTube channel (see [YouTubeMatcher]). Matching reads the channel's
 * free uploads feed after each refresh; setting a channel also pages through its uploads with the
 * API, when this build has a key, to match the back catalogue. Comments always need the key.
 */
class YouTubeRepository(
    private val db: AppDatabase,
    private val api: YouTubeApi,
    private val channelFeed: YouTubeChannelFeed,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val episodes = db.episodeDao()
    private val podcasts = db.podcastDao()

    /** Whether comments can be shown (this build has an API key). */
    val hasApiKey: Boolean get() = api.isConfigured

    // ---- Links ----

    /** Links [input] (a video link or id) to the episode. False when it isn't a YouTube video. */
    suspend fun linkVideo(episodeId: Long, input: String): Boolean {
        val id = YouTubeIds.videoId(input) ?: return false
        episodes.setYouTubeLink(episodeId, id, YouTubeLinkSource.MANUAL)
        return true
    }

    /** No video for the episode, even if the feed or channel has one. */
    suspend fun removeLink(episodeId: Long) = episodes.setYouTubeLink(episodeId, null, YouTubeLinkSource.REMOVED)

    /** Forgets the user's choice: the feed's link or a channel match applies again. */
    suspend fun resetLink(episodeId: Long) {
        episodes.setYouTubeLink(episodeId, null, null)
        val podcastId = episodes.get(episodeId)?.podcastId ?: return
        if (podcasts.getSettings(podcastId)?.youtubeChannelId != null) runCatchingReported("match") { matchChannel(podcastId, deep = false) }
    }

    // ---- Channels ----

    /**
     * Sets the podcast's channel from a link, `@handle` or id ([input] blank turns it off), then
     * matches its videos to episodes. Earlier channel matches are dropped when the channel changes.
     */
    suspend fun setChannel(podcastId: Long, input: String?): ChannelResult {
        val settings = podcasts.getSettings(podcastId) ?: PodcastSettingsEntity(podcastId = podcastId)
        if (input.isNullOrBlank()) {
            episodes.clearChannelMatches(podcastId)
            podcasts.upsertSettings(settings.copy(youtubeChannelId = null, youtubeChannelTitle = null))
            return ChannelResult.Cleared
        }
        val ref = YouTubeIds.channel(input)
            ?: return ChannelResult.Invalid("That isn't a YouTube channel link or @handle")
        val channel = try {
            resolve(ref)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(e, "channel")
            return ChannelResult.Invalid("Couldn't look up the channel: ${e.message}")
        } ?: return ChannelResult.Invalid(
            if (ref !is ChannelRef.Id && !api.isConfigured) {
                "Handles need a YouTube API key in this build; paste the channel's youtube.com/channel/UC… link instead"
            } else {
                "No such channel"
            },
        )

        if (channel.id != settings.youtubeChannelId) episodes.clearChannelMatches(podcastId)
        podcasts.upsertSettings(settings.copy(youtubeChannelId = channel.id, youtubeChannelTitle = channel.title))
        val linked = try {
            matchChannel(podcastId, deep = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(e, "match")
            0
        }
        return ChannelResult.Saved(channel.title, linked)
    }

    /** The channel [ref] names, or null when it can't be found (or needs the API, which this build lacks). */
    private suspend fun resolve(ref: ChannelRef): YouTubeChannel? = when {
        api.isConfigured -> api.channel(ref)
        // Without a key, a channel id is taken on trust; its uploads feed is the check.
        ref is ChannelRef.Id -> YouTubeChannel(ref.id, channelFeed.latest(ref.id).title ?: ref.id)
        else -> null
    }

    /**
     * Matches the podcast's channel videos to its unlinked episodes. [deep] pages through the
     * channel's whole upload history with the API (when there's a key) to cover old episodes;
     * otherwise only the latest uploads are read, from the keyless feed. Returns how many were linked.
     */
    suspend fun matchChannel(podcastId: Long, deep: Boolean): Int = traced("youtube.match") {
        val channelId = podcasts.getSettings(podcastId)?.youtubeChannelId ?: return@traced 0
        val since = if (deep) 0L else clock() - RECENT_MS
        val candidates = episodes.unlinkedForPodcast(podcastId, since).filter { it.feedYouTubeVideo() == null }
        if (candidates.isEmpty()) return@traced 0

        val videos = if (deep && api.isConfigured) {
            allUploads(channelId, oldest = candidates.minOf { it.pubDate })
        } else {
            latestUploads(channelId)
        }
        val taken = episodes.linkedVideoIds(podcastId).toHashSet()
        episodes.linksForPodcast(podcastId).mapNotNullTo(taken) { YouTubeIds.videoId(it) }

        val matches = YouTubeMatcher.match(candidates.map(EpisodeEntity::toMatch), videos, taken)
        db.withTransaction {
            matches.forEach { (episodeId, videoId) -> episodes.setYouTubeLink(episodeId, videoId, YouTubeLinkSource.CHANNEL) }
        }
        matches.size
    }

    /** Runs a quick match for every podcast with a channel. Errors are reported, not thrown. */
    suspend fun matchAllChannels() {
        for (s in podcasts.settingsWithYouTubeChannel()) {
            runCatchingReported("match") { matchChannel(s.podcastId, deep = false) }
        }
    }

    /** Latest uploads from the keyless feed, or one API page when the feed fails and there's a key. */
    private suspend fun latestUploads(channelId: String): List<YouTubeVideo> =
        try {
            channelFeed.latest(channelId).videos
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!api.isConfigured) throw e
            ErrorReports.handled(e, FEATURE, url = YOUTUBE_URL, tags = mapOf("part" to "channel_feed"))
            api.uploads(channelId).items
        }

    /** Uploads newest first, back to a little before [oldest], up to [MAX_PAGES] API pages. */
    private suspend fun allUploads(channelId: String, oldest: Long): List<YouTubeVideo> {
        val all = mutableListOf<YouTubeVideo>()
        var token: String? = null
        repeat(MAX_PAGES) {
            val page = api.uploads(channelId, token)
            all += page.items
            token = page.nextPageToken
            val reachedOldest = page.items.isNotEmpty() && page.items.minOf { it.publishedAt } < oldest - MARGIN_MS
            if (token == null || reachedOldest) return all
        }
        return all
    }

    // ---- Comments ----

    private val cache = object : LinkedHashMap<String, Pair<Long, Any?>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Any?>>?) = size > CACHE_SIZE
    }

    /** Title, channel and comment count of a video; null when it's gone or private. Cached briefly. */
    suspend fun video(videoId: String): YouTubeVideoInfo? = cached("v:$videoId") { api.video(videoId) }

    /** A page of comment threads. The first page is cached briefly, so reopening the screen is free. */
    suspend fun comments(videoId: String, order: CommentOrder, pageToken: String? = null): YouTubePage<YouTubeThread> {
        val load: suspend () -> YouTubePage<YouTubeThread> = {
            traced("youtube.comments") { api.commentThreads(videoId, order, pageToken) }
        }
        return if (pageToken == null) cached("c:$videoId:${order.name}") { load() } else load()
    }

    suspend fun replies(parentId: String, pageToken: String? = null): YouTubePage<YouTubeComment> =
        api.replies(parentId, pageToken)

    fun clearCache() = synchronized(cache) { cache.clear() }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> cached(key: String, load: suspend () -> T): T {
        val now = clock()
        synchronized(cache) { cache[key] }?.let { (at, value) -> if (now - at < CACHE_MS) return value as T }
        val value = load()
        synchronized(cache) { cache[key] = now to value }
        return value
    }

    // ---- Errors and tracing ----

    /** Reports [e] unless it's an expected API answer (comments off, quota used up). */
    fun report(e: Throwable, part: String) {
        if (e is CancellationException) return
        if (e is YouTubeApiException && (e.isExpected || e.reason == "noKey")) return
        ErrorReports.handled(e, FEATURE, url = YOUTUBE_URL, tags = mapOf("part" to part))
    }

    private suspend fun runCatchingReported(part: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(e, part)
        }
    }

    /** Runs [block] in a Sentry performance transaction (a no-op when tracing is off). */
    private suspend fun <T> traced(name: String, block: suspend () -> T): T {
        val tx = Sentry.startTransaction(name, name, TransactionOptions().apply { isBindToScope = false })
        return try {
            block().also { tx.finish(SpanStatus.OK) }
        } catch (e: CancellationException) {
            tx.finish(SpanStatus.CANCELLED)
            throw e
        } catch (e: Exception) {
            tx.throwable = e
            tx.finish(SpanStatus.INTERNAL_ERROR)
            throw e
        }
    }

    companion object {
        const val FEATURE = "youtube"
        private const val YOUTUBE_URL = "https://www.youtube.com/"

        /** A refresh only matches episodes from the last 60 days. */
        private const val RECENT_MS = 60L * 24 * 60 * 60 * 1000

        /** Up to 1,000 uploads (20 quota units) when a channel is set. */
        private const val MAX_PAGES = 20
        private const val MARGIN_MS = YouTubeMatcher.MAX_DAYS * 24L * 60 * 60 * 1000

        private const val CACHE_MS = 10L * 60 * 1000
        private const val CACHE_SIZE = 30
    }
}

private fun EpisodeEntity.toMatch() = EpisodeToMatch(id, title, pubDate)
