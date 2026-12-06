package ca.gibert.podcastplayer.download

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import ca.gibert.podcastplayer.PodcastPlayerApp
import ca.gibert.podcastplayer.monitoring.ErrorReports
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Handles the Cancel action on a download notification, whichever path runs the download. */
class DownloadCancelReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val episodeId = intent.getLongExtra(Downloads.KEY_EPISODE_ID, -1)
        if (episodeId < 0) return
        val container = (context.applicationContext as PodcastPlayerApp).container
        val pending = goAsync()
        container.appScope.launch {
            try {
                container.downloads.cancel(episodeId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "download_cancel")
            } finally {
                pending.finish()
            }
        }
    }
}
