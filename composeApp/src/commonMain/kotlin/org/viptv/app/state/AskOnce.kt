package org.viptv.app.state

import kotlinx.coroutines.Job
import org.viptv.app.connection.RemoteConnection
import kotlin.concurrent.Volatile

internal class PageRead(val connection: RemoteConnection?, val profile: String?) {
    var job: Job? = null
    var asked: Any? = null
    @Volatile var answered = false
}

internal fun ApplicationController.pageRead(page: String): PageRead? =
    pageReads[page]?.takeIf { it.connection === connection && it.profile == mutable.value.selectedProfile }

internal fun ApplicationController.askOnce(page: String, read: () -> Job?) {
    val profile = mutable.value.selectedProfile
    if (pageRead(page)?.job?.isActive == true) return
    val started = read() ?: return
    pageReads[page] = PageRead(connection, profile).also { it.job = started }
}

internal fun ApplicationController.runOnce(page: String, operation: suspend () -> Unit) = askOnce(page) { run(operation = operation); job }

internal fun ApplicationController.readList(list: Screen, pending: (ApplicationState) -> ApplicationState = { it }, operation: suspend () -> Unit) {
    val read = PageRead(connection, mutable.value.selectedProfile)
    run(pending) { operation(); read.answered = true }
    read.asked = mutable.value.asks(list)
    read.job = job
    pageReads[list.name] = read
}

internal fun ApplicationController.readListOnce(list: Screen, operation: suspend () -> Unit) {
    if (!reading(list)) readList(list, operation = operation)
}
