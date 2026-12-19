package ca.gibert.podcastplayer

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.ui.AppRoot
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.theme.EInk
import ca.gibert.podcastplayer.ui.theme.PodcastPlayerTheme
import io.sentry.Sentry
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    /** Episode to open, set from notification taps. */
    private val openEpisode = MutableStateFlow<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as PodcastPlayerApp).container
        handleIntent(intent)

        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle(AppSettings())
            CompositionLocalProvider(LocalContainer provides container) {
                val eink = EInk.enabled(settings.display)
                // Tags Sentry reports, so problems seen only in E Ink mode stand out.
                LaunchedEffect(eink) { Sentry.setTag("eink", eink.toString()) }
                PodcastPlayerTheme(settings.theme, eink) {
                    AppRoot(
                        openEpisodeRequests = openEpisode,
                        onEpisodeRequestHandled = { openEpisode.value = null },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as PodcastPlayerApp).container.player.connect()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val id = intent?.getLongExtra(EXTRA_EPISODE_ID, -1L) ?: -1L
        if (id > 0) openEpisode.value = id
    }

    companion object {
        const val EXTRA_EPISODE_ID = "episode_id"
    }
}
