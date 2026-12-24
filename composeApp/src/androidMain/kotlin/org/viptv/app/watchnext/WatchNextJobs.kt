package org.viptv.app.watchnext

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal class WatchNextJobs(private val context: Context, private val now: () -> Long = System::currentTimeMillis) {
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    fun follow(row: WatchNextMemory) {
        if (row.serverOwner == null) scheduler.cancel(REFRESH)
        else if (scheduler.getPendingJob(REFRESH) == null)
            scheduler.schedule(job(REFRESH).setPeriodic(REFRESH_MILLIS).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
        val expires = row.expiresAtMillis
        if (expires == null) scheduler.cancel(EXPIRE)
        else scheduler.schedule(job(EXPIRE).setMinimumLatency((expires - now()).coerceIn(0, KEPT_UNANSWERED_MILLIS)).build())
    }

    private fun job(id: Int): JobInfo.Builder {
        val job = JobInfo.Builder(id, ComponentName(context, WatchNextJobService::class.java))
        // Scheduling a persisted job without this permission throws.
        if (context.checkSelfPermission(Manifest.permission.RECEIVE_BOOT_COMPLETED) == PackageManager.PERMISSION_GRANTED) job.setPersisted(true)
        return job
    }

    companion object {
        const val REFRESH = 4104
        // Without a network condition: a TV that stays offline must still lose an old row.
        const val EXPIRE = 4105
        const val REFRESH_MILLIS = 6L * 60 * 60 * 1000
    }
}

class WatchNextJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val check = AndroidWatchNext.check ?: return false
        running[params.jobId] = scope.launch {
            val checked = check.run()
            jobFinished(params, !checked && params.jobId == WatchNextJobs.EXPIRE)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
