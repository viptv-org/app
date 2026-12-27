package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.RemoteConnection

internal class AddonOperationOwner(
    val session: SessionOwner,
    val page: ShownPage,
    private val coroutine: Job?,
) {
    val device: LocalConnection? = session.local
    val remote: RemoteConnection? = session.remote
    val profile: String? = session.profile

    suspend fun requireCurrent(controller: ApplicationController) {
        currentCoroutineContext().ensureActive()
        coroutine?.ensureActive()
        if (!controller.owns(session)) throw CancellationException("Add-on operation was replaced.")
    }
}

internal suspend fun ApplicationController.addonOperationOwner(session: SessionOwner = sessionOwner()) =
    AddonOperationOwner(session, shownPage(), currentCoroutineContext()[Job])

/** A session left while its write was on the way reads what the host has now once the viewer is back. */
internal suspend fun ApplicationController.savedAfterLeaving(owner: AddonOperationOwner): Boolean {
    currentCoroutineContext().ensureActive()
    if (owns(owner.session)) return false
    updateSession(owner.session) { it.copy(addonsLoaded = false, sourceIntegrationsLoaded = false) }
    return true
}

internal suspend fun ApplicationController.beginAddonRead() =
    addonOperationOwner().also { addonRead = currentCoroutineContext()[Job] }
