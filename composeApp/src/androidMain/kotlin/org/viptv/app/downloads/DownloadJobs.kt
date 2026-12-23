package org.viptv.app.downloads

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PersistableBundle
import android.util.Log

internal class DownloadJobs(private val context: Context) {
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    private data class Terms(val unmetered: Boolean, val validated: Boolean = false, val dueAtMillis: Long? = null, val recheck: Boolean = false)

    fun scheduleTransfer(demand: DownloadDemand, opened: Boolean): Boolean {
        val terms = Terms(unmetered(demand))
        val userWaits = demand.userStarted && demand.phase != DownloadPhase.Later
        if (!userWaits || demand.phase == DownloadPhase.WaitingForNetwork && satisfied(terms)) { scheduler.cancel(TRANSFER); return false }
        val pending = pending(TRANSFER)
        if (pending == terms.toString() && !opened) return true
        if (schedule(TRANSFER, terms)) return true
        if (pending == terms.toString() || pending == ANY_NETWORK.toString()) return true
        scheduler.cancel(TRANSFER)
        return false
    }

    fun relaxTransfer(demand: DownloadDemand) {
        if (demand.phase == DownloadPhase.Ready && !demand.wifiOnly && pending(TRANSFER) == UNMETERED.toString()) schedule(TRANSFER, ANY_NETWORK)
    }

    fun scheduleBackground(demand: DownloadDemand) {
        val waiting = demand.phase == DownloadPhase.WaitingForNetwork
        val network = Terms(unmetered(demand), validated = demand.phase != DownloadPhase.Ready)
        val terms = network.copy(dueAtMillis = demand.dueAtMillis, recheck = waiting && satisfied(network))
        if (pending(BACKGROUND) == terms.toString()) return
        if (!schedule(BACKGROUND, terms)) Log.w(TAG, "Android refused the download job; downloads continue when VIPTV is opened.")
    }

    fun cancelBackground() = scheduler.cancel(BACKGROUND)

    fun cancelAll() { scheduler.cancel(BACKGROUND); scheduler.cancel(TRANSFER) }

    private fun pending(id: Int): String? = scheduler.getPendingJob(id)?.extras?.getString(TERMS)

    private fun schedule(id: Int, terms: Terms): Boolean {
        val builder = JobInfo.Builder(id, ComponentName(context, DownloadJobService::class.java))
            .setExtras(PersistableBundle().apply { putString(TERMS, terms.toString()) })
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
        demand.wifiOnly && (demand.phase == DownloadPhase.WaitingForNetwork || satisfied(UNMETERED))

    private fun satisfied(terms: Terms): Boolean {
        val network = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!terms.validated || network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) &&
            (!terms.unmetered || network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }

    companion object {
        const val BACKGROUND = 4102
        const val TRANSFER = 4103
        private const val TAG = "VIPTV_DOWNLOADS"
        private const val TERMS = "terms"
        private const val RECHECK_MILLIS = 15L * 60L * 1000L
        private val ANY_NETWORK = Terms(unmetered = false)
        private val UNMETERED = Terms(unmetered = true)
    }
}
