package org.viptv.app.downloads

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

class DownloadService : Service(), DownloadHost {
    private var lastStart = 0
    override val userVisible = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val hosting = AndroidDownloads.hosting
        if (hosting == null || Build.VERSION.SDK_INT >= 34) { stopSelf(); return START_NOT_STICKY }
        if (!allowed { foreground(hosting.notification()) }) { hosting.refused(); stopSelf(startId); return START_NOT_STICKY }
        if (hosting.start(this)) return START_STICKY
        finish(replaced = false)
        return START_NOT_STICKY
    }

    override fun show(notification: Notification) = getSystemService(NotificationManager::class.java).notify(DownloadNotifications.ID, notification)

    override fun finish(replaced: Boolean) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(lastStart)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        AndroidDownloads.hosting?.stop(this)
        finish(replaced = false)
    }

    override fun onDestroy() {
        AndroidDownloads.hosting?.stop(this, byUser = true)
        super.onDestroy()
    }

    private fun foreground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(DownloadNotifications.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(DownloadNotifications.ID, notification)
    }

    companion object {
        internal fun start(context: Context): Boolean = allowed { context.startForegroundService(Intent(context, DownloadService::class.java)) }

        private fun allowed(start: () -> Unit): Boolean = try { start(); true } catch (error: IllegalStateException) {
            if (Build.VERSION.SDK_INT < 31 || error !is ForegroundServiceStartNotAllowedException) throw error
            false
        }
    }
}
