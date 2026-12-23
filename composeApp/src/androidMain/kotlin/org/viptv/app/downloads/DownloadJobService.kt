package org.viptv.app.downloads

import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build

class DownloadJobService : JobService() {
    // A job scheduled again while it runs can start before its earlier run is stopped, under the same id.
    private val hosts = mutableMapOf<String?, JobHost>()

    override fun onStartJob(params: JobParameters): Boolean {
        val host = JobHost(params)
        if (AndroidDownloads.hosting?.start(host) != true) return false
        hosts[DownloadJobs.run(params)] = host
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val host = hosts.remove(DownloadJobs.run(params)) ?: return false
        host.clear()
        val byUser = Build.VERSION.SDK_INT >= 31 && params.stopReason == JobParameters.STOP_REASON_USER
        return AndroidDownloads.hosting?.stop(host, byUser) == true
    }

    private inner class JobHost(private val params: JobParameters) : DownloadHost {
        private val manager = getSystemService(NotificationManager::class.java)
        override val userVisible = params.jobId == DownloadJobs.TRANSFER

        override fun show(notification: Notification) {
            if (Build.VERSION.SDK_INT >= 34) setNotification(params, DownloadNotifications.ID, notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
            else manager.notify(DownloadNotifications.ID, notification)
        }

        override fun finish(replaced: Boolean) {
            hosts.remove(DownloadJobs.run(params), this)
            if (!replaced) clear()
            jobFinished(params, false)
        }

        fun clear() { if (Build.VERSION.SDK_INT < 34) manager.cancel(DownloadNotifications.ID) }
    }
}
