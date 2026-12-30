package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import org.viptv.app.connection.*

private const val connectionAdded = "Connection added."

private fun ApplicationController.xtreamRemote(): RemoteConnection =
    connection ?: throw LocalFailure("Xtream connections need a server account.")

internal suspend fun ApplicationController.loadXtreamConnections(notice: String? = null) {
    val remote = xtreamRemote()
    val session = sessionOwner()
    try {
        val (connections, defaultLive) = readBesideWrites(MutationKind.Xtream) { remote.xtreamConnections() to remote.xtreamDefaultLive() }
        val own = currentCoroutineContext()[RunningWrite]
        updateSession(session) { next -> withRunning(MutationKind.Xtream, own,
            next.copy(xtreamConnections = connections, xtreamConnectionsError = null, xtreamDefaultLive = defaultLive, xtreamNotice = notice))
        }
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        if (error is RemoteFailure && error.status == 401) throw error
        updateSession(session) { next ->
            next.copy(xtreamConnectionsError =
                if (error is RemoteFailure && error.status == 403) error.message else "Could not load connections.")
        }
    }
}

private suspend fun ApplicationController.publishXtreamDefaultLive(remote: RemoteConnection, session: SessionOwner) {
    val defaultLive = readBesideWrites(MutationKind.Xtream) { remote.xtreamDefaultLive() }
    val own = currentCoroutineContext()[RunningWrite]
    updateSession(session) { next -> withRunning(MutationKind.Xtream, own, next.copy(xtreamDefaultLive = defaultLive)) }
}

fun ApplicationController.refreshServerSources() = runOnce("Source integrations") {
    coroutineScope {
        launch { loadXtreamConnections() }
        loadSourceIntegrations()
    }
}

internal fun xtreamFormTarget(id: Long?) = MutationTarget(MutationKind.Xtream, "form:${id ?: "new"}")

// The form closes on the server's answer, not on the reloads after it: a second press would add the connection twice.
fun ApplicationController.createXtreamConnection(name: String, url: String, username: String, password: String,
    scopes: XtreamScopes, onSaved: () -> Unit = {}) = mutate(xtreamFormTarget(null)) {
    val remote = xtreamRemote()
    val session = sessionOwner()
    val created = remote.createXtreamConnection(name, url, username, password, scopes)
    updateSession(session) { next ->
        next.copy(xtreamConnections = next.xtreamConnections?.let { list -> (list.filterNot { it.id == created.id } + created).sortedBy { it.id } },
            xtreamNotice = connectionAdded)
    }
    onSaved()
    if (!owns(session)) return@mutate
    if (mutable.value.xtreamConnections == null) loadXtreamConnections(connectionAdded) else publishXtreamDefaultLive(remote, session)
    profileConfigurationChanged()
}

fun ApplicationController.updateXtreamConnection(id: Long, name: String, scopes: XtreamScopes, onSaved: () -> Unit = {}) =
    mutate(xtreamFormTarget(id)) {
    val remote = xtreamRemote()
    val session = sessionOwner()
    val updated = remote.updateXtreamConnection(id, name, scopes)
    updateSession(session) { next ->
        next.copy(xtreamConnections = next.xtreamConnections?.map { if (it.id == id) updated else it },
            xtreamNotice = "Connection saved.")
    }
    onSaved()
    if (!owns(session)) return@mutate
    publishXtreamDefaultLive(remote, session)
    profileConfigurationChanged()
}

fun ApplicationController.replaceXtreamPassword(id: Long, password: String, onSaved: () -> Unit = {}) =
    mutate(xtreamFormTarget(id)) {
    val remote = xtreamRemote()
    val session = sessionOwner()
    val updated = remote.replaceXtreamPassword(id, password)
    updateSession(session) { next ->
        next.copy(xtreamConnections = next.xtreamConnections?.map { if (it.id == id) updated else it },
            xtreamNotice = "Password replaced.")
    }
    onSaved()
    if (!owns(session)) return@mutate
    profileConfigurationChanged()
}

fun ApplicationController.checkXtreamConnection(id: Long) = mutate(xtreamActionTarget(id),
    message = { notDone("Could not check this connection.", it) }) {
    val remote = xtreamRemote()
    val session = sessionOwner()
    val checked = remote.checkXtreamConnection(id)
    updateSession(session) { next ->
        next.copy(xtreamConnections = next.xtreamConnections?.map { if (it.id == id) checked else it },
            xtreamNotice = "Connection info checked.")
    }
    if (!owns(session)) return@mutate
    profileConfigurationChanged()
}

fun ApplicationController.syncXtreamConnection(id: Long) = mutate(xtreamActionTarget(id),
    message = { notDone("Could not sync this connection.", it) }) {
    val remote = xtreamRemote()
    val session = sessionOwner()
    val refresh = remote.syncXtreamConnection(id)
    updateSession(session) { next ->
        next.copy(xtreamConnections = next.xtreamConnections?.map { if (it.id == id) it.copy(refresh = refresh) else it },
            xtreamNotice = "Sync requested. Refresh the list to check progress.")
    }
}

fun ApplicationController.setXtreamDefaultLive(id: Long) {
    val before = mutable.value
    mutate(xtreamActionTarget(id),
        optimistic = { it.copy(xtreamDefaultLive = id) },
        revert = { it.copy(xtreamDefaultLive = before.xtreamDefaultLive) }) {
        val remote = xtreamRemote()
        val session = sessionOwner()
        val selected = remote.setXtreamDefaultLive(id)
        updateSession(session) { next ->
            next.copy(xtreamDefaultLive = selected, xtreamNotice = "Default live playlist saved.")
        }
        if (!owns(session)) return@mutate
        profileConfigurationChanged()
    }
}

fun ApplicationController.deleteXtreamConnection(id: Long) {
    val before = mutable.value
    mutate(xtreamActionTarget(id),
        optimistic = { state -> state.copy(xtreamConnections = state.xtreamConnections?.filterNot { it.id == id },
            xtreamDefaultLive = state.xtreamDefaultLive.takeUnless { it == id }) },
        revert = { it.copy(xtreamConnections = before.xtreamConnections, xtreamDefaultLive = before.xtreamDefaultLive) },
        message = { notDone("Could not remove this connection.", it) }) {
        val remote = xtreamRemote()
        val session = sessionOwner()
        remote.deleteXtreamConnection(id)
        updateSession(session) { next ->
            next.copy(xtreamConnections = next.xtreamConnections?.filterNot { it.id == id }, xtreamNotice = "Connection removed.")
        }
        if (!owns(session)) return@mutate
        publishXtreamDefaultLive(remote, session)
        profileConfigurationChanged()
    }
}

internal fun xtreamTarget(id: Long) = "Xtream connection $id"
internal fun xtreamActionTarget(id: Long) = MutationTarget(MutationKind.Xtream, xtreamTarget(id))
