package ca.gibert.podcastplayer.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import ca.gibert.podcastplayer.MainActivity
import ca.gibert.podcastplayer.R
import ca.gibert.podcastplayer.adskip.AdCheckCancelReceiver
import ca.gibert.podcastplayer.download.DownloadCancelReceiver
import ca.gibert.podcastplayer.download.Downloads

data class NewEpisodeNotice(val episodeId: Long, val podcastTitle: String, val episodeTitle: String)

class Notifier(private val context: Context) {

    fun createChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DOWNLOADS, "Downloads", NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_NEW_EPISODES, "New episodes", NotificationManager.IMPORTANCE_DEFAULT),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_AD_DETECTION, "Ad detection", NotificationManager.IMPORTANCE_LOW),
        )
    }

    /** Ongoing notification while an episode is checked for ads; [progress] is 0..1 or null when unknown. */
    fun adDetectionProgress(title: String, progress: Float?, episodeId: Long): Notification {
        val cancel = PendingIntent.getBroadcast(
            context,
            (episodeId % Int.MAX_VALUE).toInt(),
            Intent(context, AdCheckCancelReceiver::class.java).putExtra(AdCheckCancelReceiver.KEY_EPISODE_ID, episodeId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_AD_DETECTION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText("Looking for ads")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppIntent(null))
            .addAction(0, "Cancel", cancel)
        if (progress != null && progress >= 0f) {
            val pct = (progress * 100).toInt().coerceIn(0, 100)
            builder.setProgress(100, pct, false).setSubText("$pct%")
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    fun downloadProgress(title: String, bytes: Long, total: Long?, episodeId: Long): Notification {
        val cancel = PendingIntent.getBroadcast(
            context,
            (episodeId % Int.MAX_VALUE).toInt(),
            Intent(context, DownloadCancelReceiver::class.java).putExtra(Downloads.KEY_EPISODE_ID, episodeId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText("Downloading")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppIntent(null))
            .addAction(0, "Cancel", cancel)
        if (total != null && total > 0) {
            val pct = ((bytes * 100) / total).toInt().coerceIn(0, 100)
            builder.setProgress(100, pct, false).setSubText("$pct%")
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    /** Posts or updates a download's progress (downloads that aren't user-initiated jobs). */
    @SuppressLint("MissingPermission")
    fun showDownloadProgress(notificationId: Int, notification: Notification) {
        if (!canNotify()) return
        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        } catch (_: SecurityException) {
            // Permission revoked in between: progress still shows in the app.
        }
    }

    fun cancelDownloadProgress(notificationId: Int) {
        NotificationManagerCompat.from(context).cancel(notificationId)
    }

    /** Posts or updates an ad check's progress. */
    @SuppressLint("MissingPermission")
    fun showAdDetectionProgress(notificationId: Int, notification: Notification) {
        if (!canNotify()) return
        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        } catch (_: SecurityException) {
            // Permission revoked in between: progress still shows in the app.
        }
    }

    fun cancelAdDetectionProgress(notificationId: Int) {
        NotificationManagerCompat.from(context).cancel(notificationId)
    }

    @SuppressLint("MissingPermission")
    fun newEpisodes(notices: List<NewEpisodeNotice>) {
        if (notices.isEmpty() || !canNotify()) return
        val nm = NotificationManagerCompat.from(context)
        if (notices.size > BATCH_THRESHOLD) {
            val style = NotificationCompat.InboxStyle()
            notices.take(6).forEach { style.addLine("${it.podcastTitle}: ${it.episodeTitle}") }
            if (notices.size > 6) style.setSummaryText("+${notices.size - 6} more")
            val n = NotificationCompat.Builder(context, CHANNEL_NEW_EPISODES)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("${notices.size} new episodes")
                .setContentText(notices.joinToString { it.podcastTitle }.take(120))
                .setStyle(style)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent(null))
                .build()
            nm.notify(SUMMARY_ID, n)
        } else {
            for (notice in notices) {
                val n = NotificationCompat.Builder(context, CHANNEL_NEW_EPISODES)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(notice.podcastTitle)
                    .setContentText(notice.episodeTitle)
                    .setAutoCancel(true)
                    .setGroup(GROUP_NEW)
                    .setContentIntent(openAppIntent(notice.episodeId))
                    .build()
                nm.notify(EPISODE_ID_BASE + (notice.episodeId % 100_000).toInt(), n)
            }
        }
    }

    private fun canNotify(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun openAppIntent(episodeId: Long?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (episodeId != null) putExtra(MainActivity.EXTRA_EPISODE_ID, episodeId)
        }
        return PendingIntent.getActivity(
            context,
            (episodeId ?: 0L).toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val CHANNEL_DOWNLOADS = "downloads"
        const val CHANNEL_NEW_EPISODES = "new_episodes"
        const val CHANNEL_AD_DETECTION = "ad_detection"
        private const val GROUP_NEW = "new_episodes"
        private const val BATCH_THRESHOLD = 3
        private const val SUMMARY_ID = 1
        private const val EPISODE_ID_BASE = 200_000
    }
}
