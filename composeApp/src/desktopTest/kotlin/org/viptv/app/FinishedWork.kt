package org.viptv.app

import kotlinx.coroutines.joinAll
import org.viptv.app.state.ApplicationController

/** Waits for the page's own work and for every write on its way to the host. */
internal suspend fun ApplicationController.finishWork() {
    while (true) {
        val running = (writes.jobs { true } + listOfNotNull(job, addonFollowUp)).filterNot { it.isCompleted }
        if (running.isEmpty()) return
        running.joinAll()
    }
}
