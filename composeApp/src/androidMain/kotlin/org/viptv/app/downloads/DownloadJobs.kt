package org.viptv.app.downloads

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PersistableBundle
import android.util.Log
import java.util.UUID

internal class DownloadJobs(private val context: Context) {
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    private var backedOff = true

    private data class Terms(val unmetered: Boolean, val validated: Boolean = false, val dueAtMillis: Long? = null, val recheck: Boolean = false) {
        fun extras() = PersistableBundle().apply {
            putString(RUN, UUID.randomUUID().toString())
            putBoolean(UNMETERED, unmetered)
            putBoolean(VALIDATED, validated)
            dueAtMillis?.let { putLong(DUE_AT, it) }
            putBoolean(RECHECK, recheck)
        }
    }

    fun scheduleTransfer(demand: DownloadDemand, opened: Boolean): Boolean {
        val pending = pending(TRANSFER)
        if (!demand.userStarted || demand.phase != DownloadPhase.Ready && demand.phase != DownloadPhase.WaitingForNetwork) return pending != null
        val terms = Terms(unmetered(demand))
        if (pending == terms && !(opened && backedOff)) return true
        if (schedule(TRANSFER, terms)) { backedOff = false; return true }
        if (pending == terms || pending == Terms(unmetered = false)) return true
        scheduler.cancel(TRANSFER)
        return false
    }

    fun stopped() { backedOff = true }

    fun relaxTransfer(demand: DownloadDemand) {
        if (demand.phase == DownloadPhase.Ready && !demand.wifiOnly && pending(TRANSFER) == Terms(unmetered = true)) schedule(TRANSFER, Terms(unmetered = false))
    }

    fun scheduleBackground(demand: DownloadDemand) {
        val waiting = demand.phase == DownloadPhase.WaitingForNetwork || demand.phase == DownloadPhase.WaitingForInternet
        val network = Terms(unmetered(demand), validated = demand.phase != DownloadPhase.Ready)
        val terms = network.copy(dueAtMillis = demand.dueAtMillis, recheck = waiting && satisfied(network))
        val pending = pending(BACKGROUND)
        if (pending == terms || demand.phase == DownloadPhase.Ready && pending != null && startable(pending, terms)) return
        if (!schedule(BACKGROUND, terms)) Log.w(TAG, "Android refused the download job; downloads continue when VIPTV is opened.")
    }

    fun cancelBackground() = scheduler.cancel(BACKGROUND)

    fun cancelAll() { scheduler.cancel(BACKGROUND); scheduler.cancel(TRANSFER) }

    // This process may have been started for the pending job; scheduling that job again would stop it.
    private fun startable(pending: Terms, wanted: Terms): Boolean = !pending.recheck && (pending.dueAtMillis ?: 0) <= System.currentTimeMillis() &&
        (network() == null || pending.unmetered == wanted.unmetered && satisfied(pending))

    private fun pending(id: Int): Terms? = scheduler.getPendingJob(id)?.extras?.let { extras ->
        Terms(extras.getBoolean(UNMETERED), extras.getBoolean(VALIDATED), if (extras.containsKey(DUE_AT)) extras.getLong(DUE_AT) else null, extras.getBoolean(RECHECK))
    }

    private fun schedule(id: Int, terms: Terms): Boolean {
        val builder = JobInfo.Builder(id, ComponentName(context, DownloadJobService::class.java))
            .setExtras(terms.extras())
        if (Build.VERSION.SDK_INT >= 28) builder.setRequiredNetwork(request(terms))
        else builder.setRequiredNetworkType(if (terms.unmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
        if (Build.VERSION.SDK_INT >= 34 && id == TRANSFER) builder.setUserInitiated(true)
        terms.dueAtMillis?.let { builder.setMinimumLatency((it - System.currentTimeMillis()).coerceAtLeast(0)) }
        if (terms.recheck) builder.setMinimumLatency(RECHECK_MILLIS)
        return scheduler.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS
    }

    private fun request(terms: Terms): NetworkRequest = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .apply {
            if (terms.validated) addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (terms.unmetered) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }.build()

    // Android flags most VPNs as metered even over Wi-Fi, where the queue may run.
    private fun unmetered(demand: DownloadDemand): Boolean =
        demand.wifiOnly && (demand.phase == DownloadPhase.WaitingForNetwork || network() == null || satisfied(Terms(unmetered = true)))

    private fun network(): NetworkCapabilities? = connectivity.getNetworkCapabilities(connectivity.activeNetwork)

    private fun satisfied(terms: Terms): Boolean {
        val network = network() ?: return false
        return network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!terms.validated || network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) &&
            (!terms.unmetered || network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }

    companion object {
        const val BACKGROUND = 4102
        const val TRANSFER = 4103
        private const val TAG = "VIPTV_DOWNLOADS"
        private const val RUN = "run"
        private const val UNMETERED = "unmetered"
        private const val VALIDATED = "validated"
        private const val DUE_AT = "due_at"
        private const val RECHECK = "recheck"
        private const val RECHECK_MILLIS = 15L * 60L * 1000L

        fun run(params: JobParameters): String? = params.extras.getString(RUN)
    }
}
