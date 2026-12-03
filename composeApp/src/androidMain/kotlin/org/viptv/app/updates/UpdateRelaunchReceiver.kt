package org.viptv.app.updates

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper

class UpdateRelaunchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val application = context.applicationContext
        val pending = goAsync()
        val main = Handler(Looper.getMainLooper())
        main.postDelayed({
            if (!appOpened) reopen(application)
            main.postDelayed({
                if (!appOpened) notifyUpdated(application)
                pending?.finish()
            }, NOTIFY_AFTER_MILLIS)
        }, REOPEN_AFTER_MILLIS)
    }

    companion object {
        // MainActivity reads this once to show "Updated to …".
        const val EXTRA_UPDATED_TO = "org.viptv.app.updates.UPDATED_TO"

        // The launcher activity in androidApp; used only where no launch intent resolves.
        const val MAIN_ACTIVITY = "org.viptv.experiment.MainActivity"

        const val CHANNEL = "app_updates"
        const val NOTIFICATION_ID = 1245

        // Gives the installer's own status callback the first try, so the app opens once.
        const val REOPEN_AFTER_MILLIS = 2_500L
        const val NOTIFY_AFTER_MILLIS = 2_000L

        @Volatile var appOpened = false
            internal set

        fun opened(context: Context) {
            appOpened = true
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }

        internal fun launchIntent(context: Context): Intent {
            val application = context.applicationContext
            val launch = application.packageManager.getLaunchIntentForPackage(application.packageName)
                ?: Intent(Intent.ACTION_MAIN).setClassName(application.packageName, MAIN_ACTIVITY)
            return launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(EXTRA_UPDATED_TO, installedVersionName(application))
        }

        internal fun reopen(context: Context) {
            try {
                context.startActivity(launchIntent(context))
            } catch (_: RuntimeException) {
            }
        }

        // Android 10 and later refuse to open an app from the background: the notification is the way back in.
        internal fun notifyUpdated(context: Context) {
            val application = context.applicationContext
            if (Build.VERSION.SDK_INT >= 33 &&
                application.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val manager = application.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_HIGH))
            val open = PendingIntent.getActivity(application, NOTIFICATION_ID, launchIntent(application),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val version = installedVersionName(application)
            val builder = Notification.Builder(application, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("VIPTV updated")
                .setContentText(if (version.isBlank()) "Tap to open VIPTV." else "Tap to open VIPTV $version.")
                .setCategory(Notification.CATEGORY_STATUS)
                .setContentIntent(open)
                .setAutoCancel(true)
            if (Build.VERSION.SDK_INT < 34 || manager.canUseFullScreenIntent()) builder.setFullScreenIntent(open, true)
            try {
                manager.notify(NOTIFICATION_ID, builder.build())
            } catch (_: SecurityException) {
            }
        }

        @Suppress("DEPRECATION")
        internal fun installedVersionName(context: Context): String =
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }
}
