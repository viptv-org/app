package org.viptv.app.downloads

import android.app.Notification
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal interface DownloadHost {
    val userVisible: Boolean
    fun show(notification: Notification)
    fun finish(replaced: Boolean)
}

internal class DownloadHosting(private val context: Context, val engine: DownloadEngine, private val scope: CoroutineScope) {
    private val main = Handler(Looper.getMainLooper())
    private val jobs = DownloadJobs(context)
    private val notifications = DownloadNotifications(context)
    private val stops = DownloadUserStops(context)
    private var host: DownloadHost? = null
    private var watcher: Job? = null
    private var held = stops.stoppedByUser()

    fun begin() {
        notifications.clear()
        scope.launch { engine.demand.collect { place() } }
    }

    fun opened() {
        held = false
        if (host == null) stops.hosting(false)
        place(opened = true)
    }

    fun notification(): Notification = notifications.build(engine.transfers.value)

    fun start(next: DownloadHost): Boolean {
        if (held || engine.demand.value.phase == DownloadPhase.Idle) return false
        val previous = host
        if (previous?.userVisible == true && !next.userVisible) return false
        next.show(notification())
        if (previous === next) return true
        host = next
        previous?.finish(replaced = true)
        stops.hosting(true)
        engine.host(true)
        if (watcher == null) watcher = watch()
        return true
    }

    fun stop(stopping: DownloadHost, byUser: Boolean = false): Boolean {
        if (host !== stopping) return false
        host = null
        watcher?.cancel()
        watcher = null
        held = byUser
        jobs.stopped()
        engine.host(false)
        if (!byUser) stops.hosting(false)
        main.post { place() }
        return !held && engine.demand.value.phase != DownloadPhase.Idle
    }

    fun refused() {
        if (host == null) jobs.scheduleBackground(engine.demand.value)
    }

    private fun watch() = scope.launch {
        launch { engine.transfers.collect { host?.show(notifications.build(it)) } }
        engine.demand.map { it.phase == DownloadPhase.Ready }.distinctUntilChanged().collectLatest { ready ->
            if (ready) return@collectLatest
            delay(IDLE_MILLIS)
            host?.let { ended -> ended.finish(replaced = false); stop(ended) }
        }
    }

    private fun place(opened: Boolean = false) {
        val demand = engine.demand.value
        val current = host
        when {
            held || demand.phase == DownloadPhase.Idle -> if (current == null) jobs.cancelAll()
            current?.userVisible == true -> jobs.relaxTransfer(demand)
            startUserVisible(demand, opened) -> if (current == null) jobs.cancelBackground()
            current == null -> jobs.scheduleBackground(demand)
        }
    }

    private fun startUserVisible(demand: DownloadDemand, opened: Boolean): Boolean =
        if (Build.VERSION.SDK_INT >= 34) jobs.scheduleTransfer(demand, opened)
        else demand.phase == DownloadPhase.Ready && DownloadService.start(context)

    private companion object {
        const val IDLE_MILLIS = 5_000L
    }
}
