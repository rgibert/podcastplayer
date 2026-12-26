package ca.gibert.podcastplayer

import android.content.Context
import android.util.Xml
import ca.gibert.podcastplayer.adskip.AdMarker
import ca.gibert.podcastplayer.adskip.AdSkipRepository
import ca.gibert.podcastplayer.adskip.AdSkipper
import ca.gibert.podcastplayer.backup.BackupManager
import ca.gibert.podcastplayer.data.db.AppDatabase
import ca.gibert.podcastplayer.data.feed.FeedFetcher
import ca.gibert.podcastplayer.data.feed.RssParser
import ca.gibert.podcastplayer.data.remote.ITunesSearchApi
import ca.gibert.podcastplayer.data.remote.PodcastDirectory
import ca.gibert.podcastplayer.data.remote.PodcastIndexApi
import ca.gibert.podcastplayer.data.remote.selectDirectory
import ca.gibert.podcastplayer.data.repo.FolderRepository
import ca.gibert.podcastplayer.data.repo.PodcastRepository
import ca.gibert.podcastplayer.data.repo.QueueRepository
import ca.gibert.podcastplayer.data.settings.PrivacyPrefs
import ca.gibert.podcastplayer.data.settings.SettingsStore
import ca.gibert.podcastplayer.download.Downloads
import ca.gibert.podcastplayer.notifications.Notifier
import ca.gibert.podcastplayer.playback.MediaItemFactory
import ca.gibert.podcastplayer.playback.PlayerController
import ca.gibert.podcastplayer.playback.SleepTimer
import ca.gibert.podcastplayer.sync.GpodderClient
import ca.gibert.podcastplayer.sync.NextcloudLoginFlow
import ca.gibert.podcastplayer.sync.SyncEngine
import ca.gibert.podcastplayer.sync.SyncPrefs
import ca.gibert.podcastplayer.sync.SyncRecorder
import ca.gibert.podcastplayer.sync.SyncWorker
import ca.gibert.podcastplayer.youtube.YouTubeApi
import ca.gibert.podcastplayer.youtube.YouTubeChannelFeed
import ca.gibert.podcastplayer.youtube.YouTubeRepository
import io.sentry.okhttp.SentryOkHttpInterceptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import java.io.File
import java.util.concurrent.TimeUnit

/** Hand-wired dependencies, same pattern as tvtracker. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    /** Main-thread app scope; Room and OkHttp calls switch threads themselves. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val userAgent = "PodcastPlayer/${BuildConfig.APP_VERSION} (Android; +https://github.com/rgibert/podcastplayer)"

    val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        isLenient = true
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .cache(Cache(File(appContext.cacheDir, "http"), 20L * 1024 * 1024))
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
        }
        .addInterceptor(SentryOkHttpInterceptor())
        .apply {
            if (BuildConfig.DEBUG) {
                addInterceptor(HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC })
            }
        }
        .build()

    /** Same pool, longer read timeout, no cache: for large episode files. */
    val downloadClient: OkHttpClient = httpClient.newBuilder()
        .cache(null)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /**
     * For streaming episodes: no disk cache (audio would just churn the 20 MB feed cache)
     * and the same long read timeout as downloads, for slow podcast CDNs.
     */
    val streamClient: OkHttpClient = httpClient.newBuilder()
        .cache(null)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** No HTTP cache: sync responses are per-user and must always be fresh. */
    val syncClient: OkHttpClient = httpClient.newBuilder().cache(null).build()

    val db = AppDatabase.create(appContext)
    val settings = SettingsStore(appContext)
    val privacy = PrivacyPrefs(appContext)
    val notifier = Notifier(appContext)
    val syncPrefs = SyncPrefs(appContext)

    /** Local changes go to the sync outbox (when sync is on) and schedule a debounced upload. */
    val syncRecorder = SyncRecorder(
        db = db,
        isEnabled = { syncPrefs.isSyncEnabled },
        onRecorded = { SyncWorker.enqueue(appContext, SyncWorker.DEBOUNCE_SEC) },
    )

    private val newXmlParser = { Xml.newPullParser() }

    /** Podcast Index when this build has its keys, otherwise Apple's keyless directory. */
    val directory: PodcastDirectory = selectDirectory(
        podcastIndex = PodcastIndexApi(
            client = httpClient,
            json = json,
            apiKey = BuildConfig.PODCAST_INDEX_KEY,
            apiSecret = BuildConfig.PODCAST_INDEX_SECRET,
            userAgent = userAgent,
        ),
        itunes = ITunesSearchApi(
            client = httpClient,
            json = json,
            userAgent = userAgent,
            country = java.util.Locale.getDefault().country,
        ),
    )

    val downloads = Downloads(appContext, db, settings)

    /** Episodes added to Up Next are downloaded (as automatic downloads) unless turned off in Settings. */
    val queue = QueueRepository(db) { ids ->
        if (settings.current().downloadQueued) downloads.enqueue(ids, automatic = true)
    }

    val podcasts = PodcastRepository(
        db = db,
        fetcher = FeedFetcher(httpClient, RssParser(newXmlParser)),
        queue = queue,
        downloads = downloads,
        notifier = notifier,
        settings = settings,
        newXmlParser = newXmlParser,
        syncRecorder = syncRecorder,
    )

    val syncEngine = SyncEngine(
        db = db,
        prefs = syncPrefs,
        podcasts = podcasts,
        settings = settings,
        serviceFor = { GpodderClient(syncClient, json, it) },
    )
    val nextcloudLogin = NextcloudLoginFlow(syncClient, json)
    val adSkipRepository = AdSkipRepository(appContext, db, httpClient, json, settings)
    val backup = BackupManager(appContext, db, podcasts, syncPrefs, settings, adSkipRepository)

    val folders = FolderRepository(db)

    /** YouTube videos for episodes, and their comments (with this build's optional API key). */
    val youtube = YouTubeRepository(
        db = db,
        api = YouTubeApi(httpClient.newBuilder().cache(null).build(), json, BuildConfig.YOUTUBE_API_KEY),
        channelFeed = YouTubeChannelFeed(httpClient, newXmlParser),
    )


    /** Shared by the playback service (which drives it) and the player UI. */
    val adSkipper = AdSkipper(
        appScope,
        rejectSegment = { adSkipRepository.reject(it) },
        log = { io.sentry.Sentry.addBreadcrumb(it, "ad_skip") },
    )

    /** "This is an ad" in the player. */
    val adMarker = AdMarker(appScope, adSkipRepository, adSkipper)

    val mediaItems = MediaItemFactory(db)
    val sleepTimer = SleepTimer(appContext, settings)
    val player = PlayerController(appContext, appScope, mediaItems, queue, settings)
    val actions = EpisodeActions(this)
}
