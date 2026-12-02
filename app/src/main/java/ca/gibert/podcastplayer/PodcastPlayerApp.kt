package ca.gibert.podcastplayer

import android.app.Application
import ca.gibert.podcastplayer.data.settings.PrivacyPrefs
import ca.gibert.podcastplayer.work.RefreshWorker
import io.sentry.android.core.SentryAndroid
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class PodcastPlayerApp : Application() {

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
                "${BuildConfig.APPLICATION_ID}@${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}"
            // Never attach IP addresses, user identifiers, or request bodies.
            options.isSendDefaultPii = false
            options.tracesSampleRate = when {
                !privacy.performanceMonitoring -> null
                BuildConfig.DEBUG -> 1.0
                else -> 0.2
            }
        }
    }
}
