package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.viptv.app.connection.*

internal suspend fun ApplicationController.loadSourceIntegrations(operation: AddonOperationOwner? = null) {
    val owner = operation ?: addonOperationOwner()
    owner.requireCurrent(this)
    try { readSourceIntegrations(owner) }
    catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        owner.requireCurrent(this)
        if (error is RemoteFailure && error.status == 401) throw error
        updateState { next -> next.copy(sourceIntegrationError =
            if (error is RemoteFailure && error.status == 403) error.message
            else "Could not load source integrations. Try again.") }
    }
}

private suspend fun ApplicationController.readSourceIntegrations(owner: AddonOperationOwner) {
    val profile = requireNotNull(owner.profile)
    val result = readBesideWrites(MutationKind.SourceIntegration) {
        owner.device?.sourceIntegrationSchemas(profile) ?: requireNotNull(owner.remote).sourceIntegrationSchemas(profile)
    }
    owner.requireCurrent(this)
    updateState { next -> next.copy(sourceIntegrations = result, sourceIntegrationsLoaded = true, sourceIntegrationError = null) }
}

fun ApplicationController.refreshSourceIntegrations() = runOnce("Source integrations") { loadSourceIntegrations() }

internal fun sourceIntegrationTarget(connectionId: String) = MutationTarget(MutationKind.SourceIntegration, connectionId)

internal fun sourceIntegrationConfigureTarget(plugin: String) = MutationTarget(MutationKind.SourceIntegration, "configure:$plugin")

fun ApplicationController.configureSourceIntegration(plugin: String, configuration: JsonObject, onSaved: () -> Unit = {}) {
    val controller = this
    mutate(sourceIntegrationConfigureTarget(plugin),
        changed = ChangedElsewhere("Your sources were changed on another device. Save again to keep your changes.") {
            readSourceIntegrations(addonOperationOwner())
            false
        }) {
        val owner = addonOperationOwner()
        val profile = requireNotNull(owner.profile)
        val revision = mutable.value.sourceIntegrations.revision
        owner.device?.configureSourceIntegration(profile, revision, plugin, configuration)
            ?: requireNotNull(owner.remote).configureSourceIntegration(profile, revision, plugin, configuration)
        if (savedAfterLeaving(owner)) return@mutate
        profileConfigurationChanged(owner)
        owner.requireCurrent(controller)
        onSaved()
    }
}

fun ApplicationController.removeSourceIntegration(connectionId: String) = mutate(sourceIntegrationTarget(connectionId),
    message = { error -> couldNot("Could not remove this source.", error) },
    changed = ChangedElsewhere("Your sources were changed on another device. Retry to remove this one.") {
        val owner = addonOperationOwner()
        readSourceIntegrations(owner)
        val gone = mutable.value.sourceIntegrations.schemas.none { it.connection_id == connectionId }
        if (gone) profileConfigurationChanged(owner)
        gone
    }) {
    val owner = addonOperationOwner()
    val profile = requireNotNull(owner.profile)
    val revision = mutable.value.sourceIntegrations.revision
    owner.device?.removeSourceIntegration(profile, revision, connectionId)
        ?: requireNotNull(owner.remote).removeSourceIntegration(profile, revision, connectionId)
    if (savedAfterLeaving(owner)) return@mutate
    profileConfigurationChanged(owner)
}
