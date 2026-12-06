package ca.gibert.podcastplayer.adskip

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import ca.gibert.podcastplayer.PodcastPlayerApp
import ca.gibert.podcastplayer.monitoring.ErrorReports
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Handles the Cancel action on an ad check's notification: drops that check, not the whole queue. */
class AdCheckCancelReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val episodeId = intent.getLongExtra(KEY_EPISODE_ID, -1)
        if (episodeId < 0) return
        val container = (context.applicationContext as PodcastPlayerApp).container
        val pending = goAsync()
        container.appScope.launch {
            try {
                container.adSkipRepository.cancelCheck(episodeId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "ad_analysis", network = false, tags = mapOf("part" to "cancel"))
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val KEY_EPISODE_ID = "episodeId"
    }
}
