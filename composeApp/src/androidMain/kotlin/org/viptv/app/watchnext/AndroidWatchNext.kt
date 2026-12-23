package org.viptv.app.watchnext

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.tvprovider.media.tv.TvContractCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.openHomeScreenTitle
import kotlin.concurrent.thread

object AndroidWatchNext {
    const val ACTION_OPEN = "org.viptv.app.watchnext.OPEN"
    private const val EXTRA_TITLE = "org.viptv.app.watchnext.TITLE"
    private const val FIRE_TV = "amazon.hardware.fire_tv"

    @Volatile internal var shelf: WatchNextShelf? = null

    fun attach(application: Application, activity: String) {
        if (application.packageManager.hasSystemFeature(FIRE_TV)) return
        shelf = WatchNextShelf(application) { id ->
            Intent(ACTION_OPEN).setClassName(application, activity).putExtra(EXTRA_TITLE, id)
        }
    }

    fun follow(controller: ApplicationController, scope: CoroutineScope): Job? =
        shelf?.let { scope.launch { WatchNextPublisher(controller, it).follow() } }

    fun open(controller: ApplicationController, intent: Intent) {
        // Recents starts the activity again with the last card's intent.
        if (intent.action != ACTION_OPEN || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val (owner, card) = intent.getStringExtra(EXTRA_TITLE)?.let { shelf?.find(it) } ?: return
        controller.openHomeScreenTitle(owner, card)
    }
}

class WatchNextDismissedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TvContractCompat.ACTION_WATCH_NEXT_PROGRAM_BROWSABLE_DISABLED) return
        val shelf = AndroidWatchNext.shelf ?: return
        val pending = goAsync()
        thread(name = "watch-next-dismissed") {
            try { shelf.collectDismissed() } finally { pending?.finish() }
        }
    }
}
