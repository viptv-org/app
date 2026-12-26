package org.viptv.app.state

import kotlinx.coroutines.Job
import org.viptv.app.connection.RemoteConnection

enum class PartRead { Reading, ReadingAgain, Failed }

internal fun PartRead.askedAgain() = if (this == PartRead.Failed) PartRead.ReadingAgain else this

internal fun partRead(value: Any?) = if (value == null) PartRead.Failed else PartRead.Reading

internal class PageRead(val connection: RemoteConnection?, val profile: String?) {
    var job: Job? = null
    var asked: ListQuestion? = null
}

internal fun ApplicationController.pageRead(page: String): PageRead? =
    pageReads[page]?.takeIf { it.connection === connection && it.profile == mutable.value.selectedProfile }

internal fun ApplicationController.askOnce(page: String, read: () -> Job?) {
    if (pageRead(page)?.job?.isActive != true) askAnew(page, read)
}

internal fun ApplicationController.askAnew(page: String, read: () -> Job?) {
    val profile = mutable.value.selectedProfile
    val started = read() ?: return
    pageReads[page] = PageRead(connection, profile).also { it.job = started }
}

internal fun ApplicationController.runOnce(page: String, operation: suspend () -> Unit) = askOnce(page) { run(operation = operation); job }

internal fun ApplicationController.readList(list: Screen, pending: (ApplicationState) -> ApplicationState = { it }, operation: suspend () -> Unit) {
    val read = PageRead(connection, mutable.value.selectedProfile)
    run({ pending(it).askingAgain(list) }, operation = operation)
    read.asked = mutable.value.asks(list)
    read.job = job
    pageReads[list.name] = read
}

internal fun ApplicationController.readListOnce(list: Screen, operation: suspend () -> Unit) {
    if (!reading(list)) readList(list, operation = operation)
}
