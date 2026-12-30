package org.viptv.experiment

import android.content.Context
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.viptv.app.connection.offMainRemoteFactory
import org.viptv.app.player.installAndroidTvPlaybackDiagnostics
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.Screen
import org.viptv.app.state.disconnect
import org.viptv.app.state.reopenAfterUpdate
import org.viptv.app.state.reopenRoute
import org.viptv.app.state.restore
import org.viptv.app.updates.AndroidAppUpdatePlatform
import org.viptv.app.updates.AppUpdater
import org.viptv.app.updates.BuildFeeds
import org.viptv.app.updates.updateFeeds
import org.viptv.app.watchnext.AndroidWatchNext

class ApplicationModel : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val controller = ApplicationController(scope, remoteFactory = offMainRemoteFactory).apply { installAndroidTvPlaybackDiagnostics() }
    private var started = false
    private var watchNext: Job? = null
    var updater: AppUpdater? = null
        private set
    fun start(localDatabase: String, context: Context) {
        if (started) return
        started = true
        if (BuildConfig.APP_UPDATES) updater = AppUpdater(AndroidAppUpdatePlatform(context), scope) {
            controller.updateFeeds(BuildFeeds(BuildConfig.UPDATE_FEED, BuildConfig.UPDATE_FALLBACK))
        }.apply { currentRoute = controller::reopenRoute }
        // Android can start the app again under an open settings panel: the first window focus is the return.
        updater?.leftFront()
        updater?.takeReopenRoute()?.let(controller::reopenAfterUpdate)
        controller.restore(localDatabase)
        watchNext = AndroidWatchNext.follow(controller, scope)
    }
    fun foregroundReturned() {
        val current = controller.state.value
        if (!current.starting) updater?.foreground(playing = current.screen == Screen.Player)
    }
    override fun onCleared() {
        // disconnect() resets the state to signed out, which would clear the home screen row.
        watchNext?.cancel()
        controller.disconnect()
        scope.cancel()
    }
}
