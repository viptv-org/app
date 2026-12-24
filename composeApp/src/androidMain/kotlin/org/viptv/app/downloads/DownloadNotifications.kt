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

    fun build(transfers: DownloadTransfers): Notification {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val builder = Notification.Builder(context, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(launch)
            .setContentTitle(transfers.title?.let { title -> transfers.seriesTitle?.let { "$it · $title" } ?: title } ?: "Downloads")
            .setContentText(if (transfers.left > 1) "${transfers.left} downloads left" else "Downloading")
        val total = transfers.bytesTotal
        if (total != null && total > 0) builder.setProgress(1000, (transfers.bytesDone * 1000 / total).toInt(), false)
        else if (transfers.running) builder.setProgress(0, 0, true)
        return builder.build()
    }

    companion object {
        const val ID = 4101
        private const val CHANNEL = "downloads"
    }
}
