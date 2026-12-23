package org.viptv.app.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context

internal class DownloadNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val channel by lazy {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        CHANNEL
    }

    fun clear() = manager.cancel(ID)

    fun build(items: List<DownloadItem>): Notification {
        val active = items.filter { it.state == DownloadState.Downloading || it.state == DownloadState.Resolving }
        val pending = items.count { it.state == DownloadState.Queued || it.state == DownloadState.Resolving || it.state == DownloadState.Downloading }
        val current = active.firstOrNull()
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val builder = Notification.Builder(context, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(launch)
            .setContentTitle(current?.let { it.seriesTitle?.let { series -> "$series · ${it.card.title}" } ?: it.card.title } ?: "Downloads")
            .setContentText(if (pending > 1) "$pending downloads left" else "Downloading")
        val total = current?.bytesTotal
        if (current != null && total != null && total > 0) builder.setProgress(1000, (current.bytesDone * 1000 / total).toInt(), false)
        else if (current != null) builder.setProgress(0, 0, true)
        return builder.build()
    }

    companion object {
        const val ID = 4101
        private const val CHANNEL = "downloads"
    }
}
