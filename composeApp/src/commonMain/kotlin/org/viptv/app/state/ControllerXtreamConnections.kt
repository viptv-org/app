package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.viptv.app.connection.*

private const val connectionAdded = "Connection added."

private fun ApplicationController.xtreamRemote(): RemoteConnection =
    connection ?: throw LocalFailure("Xtream connections need a server account.")

internal suspend fun ApplicationController.loadXtreamConnections(notice: String? = null) {
    val remote = xtreamRemote()
    val owner = generation
    try {
        val connections = remote.xtreamConnections()
        val defaultLive = remote.xtreamDefaultLive()
        if (connection === remote && generation == owner) updateState { next ->
            next.copy(xtreamConnections = connections, xtreamConnectionsError = null, xtreamDefaultLive = defaultLive, xtreamNotice = notice)
        }
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        if (error is RemoteFailure && error.status == 401) throw error
        if (connection === remote && generation == owner) updateState { next ->
            next.copy(xtreamConnectionsError =
                if (error is RemoteFailure && error.status == 403) error.message else "Could not load connections.")
        }
    }
}

private suspend fun ApplicationController.publishXtreamDefaultLive(remote: RemoteConnection, owner: Long) {
    val defaultLive = remote.xtreamDefaultLive()
    if (connection === remote && generation == owner) updateState { next -> next.copy(xtreamDefaultLive = defaultLive) }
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
    scopes: XtreamScopes, onSaved: () -> Unit = {}) = mutate(xtreamFormTarget(null), ownsControllerJob = true) {
    val remote = xtreamRemote()
    val owner = generation
    val address = url.trim { it.isWhitespace() || it == '\uFEFF' || it == '\u200B' }
    val created = try {
        remote.createXtreamConnection(name, address, username, password, scopes)
    } catch (failure: RemoteFailure) {
        // A DNS failure happens before provider login or insertion. Other failures may follow a successful write.
        if (failure.status != 502 || failure.code != "provider_dns_unavailable") throw failure
        delay(750)
        if (connection !== remote || generation != owner) return@mutate
        remote.createXtreamConnection(name, address, username, password, scopes)
    }
    if (connection === remote && generation == owner) updateState { next ->
        next.copy(xtreamConnections = next.xtreamConnections?.let { list -> (list.filterNot { it.id == created.id } + created).sortedBy { it.id } },
            xtreamNotice = connectionAdded)
    }
    onSaved()
    if (mutable.value.xtreamConnections == null) loadXtreamConnections(connectionAdded) else publishXtreamDefaultLive(remote, owner)
    profileConfigurationChanged()
}

fun ApplicationController.updateXtreamConnection(id: Long, name: String, scopes: XtreamScopes, onSaved: () -> Unit = {}) =
    mutate(xtreamFormTarget(id), ownsControllerJob = true) {
    val remote = xtreamRemote()
    val owner = generation
    val updated = remote.updateXtreamConnection(id, name, scopes)
    if (connection === remote && generation == owner) updateState { next ->
        next.copy(xtreamConnections = next.xtreamConnections?.map { if (it.id == id) updated else it },
            xtreamNotice = "Connection saved.")
    }
    onSaved()
    publishXtreamDefaultLive(remote, owner)
    profileConfigurationChanged()
}

fun ApplicationController.replaceXtreamPassword(id: Long, password: String, onSaved: () -> Unit = {}) =
    mutate(xtreamFormTarget(id), ownsControllerJob = true) {
    val remote = xtreamRemote()
    val owner = generation
    val updated = remote.replaceXtreamPassword(id, password)
    if (connection === remote && generation == owner) updateState { next ->
        next.copy(xtreamConnections = next.xtreamConnections?.map { if (it.id == id) updated else it },
            xtreamNotice = "Password replaced.")
    }
    onSaved()
    profileConfigurationChanged()
}

fun ApplicationController.checkXtreamConnection(id: Long) = mutate(xtreamActionTarget(id),
    message = { notDone("Could not check this connection.", it) }, ownsControllerJob = true) {
    val remote = xtreamRemote()
    val owner = generation
    val checked = remote.checkXtreamConnection(id)
    if (connection === remote && generation == owner) updateState { next ->
        next.copy(xtreamConnections = next.xtreamConnections?.map { if (it.id == id) checked else it },
            xtreamNotice = "Connection info checked.")
    }
    profileConfigurationChanged()
}

fun ApplicationController.syncXtreamConnection(id: Long) = mutate(xtreamActionTarget(id),
    message = { notDone("Could not sync this connection.", it) }, ownsControllerJob = true) {
    val remote = xtreamRemote()
    val owner = generation
    val refresh = remote.syncXtreamConnection(id)
    if (connection === remote && generation == owner) updateState { next ->
        next.copy(xtreamConnections = next.xtreamConnections?.map { if (it.id == id) it.copy(refresh = refresh) else it },
            xtreamNotice = "Sync requested. Refresh the list to check progress.")
    }
}

fun ApplicationController.setXtreamDefaultLive(id: Long) {
    val before = mutable.value
    mutate(xtreamActionTarget(id),
        optimistic = { it.copy(xtreamDefaultLive = id) },
        revert = { it.copy(xtreamDefaultLive = before.xtreamDefaultLive) },
        ownsControllerJob = true) {
        val remote = xtreamRemote()
        val owner = generation
        val selected = remote.setXtreamDefaultLive(id)
        if (connection === remote && generation == owner) updateState { next ->
            next.copy(xtreamDefaultLive = selected, xtreamNotice = "Default live playlist saved.")
        }
        profileConfigurationChanged()
    }
}

fun ApplicationController.deleteXtreamConnection(id: Long) {
    val before = mutable.value
    mutate(xtreamActionTarget(id),
        optimistic = { state -> state.copy(xtreamConnections = state.xtreamConnections?.filterNot { it.id == id },
            xtreamDefaultLive = state.xtreamDefaultLive.takeUnless { it == id }) },
        revert = { it.copy(xtreamConnections = before.xtreamConnections, xtreamDefaultLive = before.xtreamDefaultLive) },
        message = { notDone("Could not remove this connection.", it) },
        ownsControllerJob = true) {
        val remote = xtreamRemote()
        val owner = generation
        remote.deleteXtreamConnection(id)
        publishXtreamDefaultLive(remote, owner)
        if (connection === remote && generation == owner) updateState { next ->
            next.copy(xtreamConnections = next.xtreamConnections?.filterNot { it.id == id }, xtreamNotice = "Connection removed.")
        }
        profileConfigurationChanged()
    }
}

internal fun xtreamTarget(id: Long) = "Xtream connection $id"
internal fun xtreamActionTarget(id: Long) = MutationTarget(MutationKind.Xtream, xtreamTarget(id))
