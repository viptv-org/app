package org.viptv.app.state

import kotlinx.coroutines.Job
import org.viptv.app.connection.RemoteConnection

internal class PageRead(val connection: RemoteConnection?, val profile: String?, val job: Job)

internal fun ApplicationController.askOnce(page: String, read: () -> Job?) {
    val profile = mutable.value.selectedProfile
    val running = pageReads[page]
    if (running != null && running.job.isActive && running.connection === connection && running.profile == profile) return
    read()?.let { pageReads[page] = PageRead(connection, profile, it) }
}

internal fun ApplicationController.runOnce(page: String, operation: suspend () -> Unit) = askOnce(page) { run(operation = operation); job }
