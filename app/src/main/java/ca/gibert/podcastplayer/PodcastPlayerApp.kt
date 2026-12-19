package ca.gibert.podcastplayer

import android.app.Application
import androidx.work.Configuration
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.backup.BackupWorker
import ca.gibert.podcastplayer.data.settings.PrivacyPrefs
import ca.gibert.podcastplayer.download.Downloads
import ca.gibert.podcastplayer.monitoring.IgnoredErrors
import ca.gibert.podcastplayer.sync.SyncWorker
import ca.gibert.podcastplayer.work.RefreshWorker
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroid
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class PodcastPlayerApp : Application(), Configuration.Provider {

    /**
     * WorkManager schedules through JobScheduler too; keep its job ids below
     * the ones download jobs use. (The default initializer is removed in the
     * manifest so this configuration is used.)
     */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setJobSchedulerJobIdRange(0, Downloads.JOB_ID_BASE - 1)
            .build()

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        initSentry(PrivacyPrefs(this))
        container = AppContainer(this)
        container.notifier.createChannels()

        // Keep the periodic refresh in step with the interval setting.
        container.appScope.launch {
            container.settings.settings
                .map { it.refreshIntervalHours }
                .distinctUntilChanged()
                .collect { RefreshWorker.schedule(this@PodcastPlayerApp, it) }
        }

        // Daily backup runs only while a file is chosen and auto-backup is on.
        container.appScope.launch {
            container.syncPrefs.status
                .map { it.autoBackup && it.backupUri != null }
                .distinctUntilChanged()
                .collect { BackupWorker.schedule(this@PodcastPlayerApp, it) }
        }

        // Pick up changes made on other devices since the app was last open.
        if (container.syncPrefs.isSyncEnabled) SyncWorker.enqueue(this)
        // Restart queued downloads (moving any left in the per-episode jobs of earlier builds).
        container.appScope.launch {
            try {
                container.downloads.resumeQueued()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "download", tags = mapOf("part" to "resume"))
            }
        }
        // Catch up on ad checks that should have run but didn't.
        container.appScope.launch {
            try {
                container.adSkipRepository.migrateLegacyWork()
                container.adSkipRepository.checkAllDownloaded()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "ad_analysis", network = false, tags = mapOf("part" to "catch_up"))
            }
        }
    }

    /**
     * Sentry runs only when a DSN was compiled in and the user hasn't turned
     * crash reporting off. Performance tracing has its own toggle. Both are
     * read at startup, so changes apply on next launch.
     */
    private fun initSentry(privacy: PrivacyPrefs) {
        val dsn = BuildConfig.SENTRY_DSN
        if (dsn.isBlank() || !privacy.crashReporting) return

        SentryAndroid.init(this) { options ->
            options.dsn = dsn
            options.environment = BuildConfig.BUILD_TYPE
            options.release =
                "${BuildConfig.APPLICATION_ID}@${BuildConfig.APP_VERSION}+${BuildConfig.VERSION_CODE}"
            // Never attach IP addresses, user identifiers, or request bodies.
            options.isSendDefaultPii = false
            // "standard" or "eink", to tell the E Ink build's reports apart.
            options.setTag("flavor", BuildConfig.FLAVOR)
            // Drop errors the app can't act on, such as DNS lookup failures.
            options.beforeSend = SentryOptions.BeforeSendCallback { event, _ -> IgnoredErrors.filter(event) }
            options.tracesSampleRate = when {
                !privacy.performanceMonitoring -> null
                BuildConfig.DEBUG -> 1.0
                else -> 0.2
            }
        }
    }
}
