package org.viptv.app.connection

import io.ktor.http.*
import kotlinx.serialization.json.*
import org.viptv.engine.wire.*

private val addonCodec = Json { ignoreUnknownKeys = true }
data class RemoteAddons(val addons: List<IntegrationConnection>, val enabled: Set<String>, val profileConfiguration: ProfileConfiguration? = null,
    val logos: Map<String, String> = emptyMap(), val configurable: Set<String> = emptySet(), val reorderable: Boolean = false,
    val tracking: Map<String, AddonTrackingStatus> = emptyMap())
private data class RemoteConfiguration(val profile: ProfileConfiguration, val connections: List<IntegrationConnection>)

private suspend fun RemoteConnection.addonConfiguration(profile: String): RemoteConfiguration {
    val response = call("/api/profiles/${profile.encodeURLPathPart()}/integrations").jsonObject
    return RemoteConfiguration(addonCodec.decodeFromJsonElement(response.getValue("configuration")),
        addonCodec.decodeFromJsonElement(response.getValue("connections")))
}

suspend fun RemoteConnection.profileConfiguration(profile: String): ProfileConfiguration =
    addonConfiguration(profile).profile

suspend fun RemoteConnection.addons(profile: String): RemoteAddons {
    val config = addonConfiguration(profile)
    val inventory = mutableListOf<IntegrationConnection>()
    val logos = mutableMapOf<String, String>()
    val configurable = mutableSetOf<String>()
    val tracking = mutableMapOf<String, AddonTrackingStatus>()
    var cursor: String? = null
    var prioritized = false
    val visited = mutableSetOf<String>()
    do {
        val page = call("/api/addons?limit=200" + (cursor?.let { "&cursor=${it.encodeURLParameter()}" } ?: "")).jsonObject
        page.getValue("items").jsonArray.forEach { element ->
            val row = element.jsonObject
            val numeric = row.getValue("id").jsonPrimitive.content
            val id = "addon:$numeric"
            (row["logo"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.startsWith("/api/addons/$numeric/logo") }?.let { logos[id] = it }
            if (row["configurable"]?.jsonPrimitive?.booleanOrNull == true) configurable += id
            if (row["priority"] is JsonPrimitive) prioritized = true
            parseAddonTrackingStatus(row)?.let { tracking[id] = it }
            inventory += config.connections.find { it.id == id } ?: IntegrationConnection(id, "stremio",
                config.profile.scope.account_id, null, row.getValue("name").jsonPrimitive.content,
                row.getValue("enabled").jsonPrimitive.boolean, config.profile.scope.revision, emptyList())
        }
        cursor = page["next_cursor"]?.jsonPrimitive?.contentOrNull
        if (cursor != null && !visited.add(cursor)) throw RemoteFailure(502, "The server repeated an add-on page.")
    } while (cursor != null)
    val enabled = config.profile.assignments.filter { it.enabled.isNotEmpty() }.map { it.connection_id }.toSet()
    return RemoteAddons(inventory.distinctBy { it.id }, enabled, config.profile, logos, configurable, reorderable = prioritized, tracking = tracking)
}

suspend fun RemoteConnection.reorderAddons(orderedIds: List<String>) {
    val numeric = orderedIds.map(::addonNumericId)
    call("/api/addons/order", HttpMethod.Put, buildJsonObject { put("addon_ids", JsonArray(numeric.map(::JsonPrimitive))) })
}

suspend fun RemoteConnection.installAddon(profile: String, address: String, consent: AddonInstallConsent? = null) {
    val body = buildJsonObject {
        put("manifest_url", address)
        if (consent != null) {
            if (consent.allowTracking) put("allow_tracking", true)
            if (consent.overlapOptIn) put("overlap_opt_in", true)
            consent.scopeFingerprint?.takeIf { it.isNotBlank() }?.let { put("scope_fingerprint", it) }
        }
    }
    val row = call("/api/addons", HttpMethod.Post, body).jsonObject
    setAddonEnabled(profile, "addon:${row.getValue("id").jsonPrimitive.content}", true)
}

suspend fun RemoteConnection.setAddonEnabled(profile: String, id: String, enabled: Boolean) {
    addonNumericId(id)
    val config = addonConfiguration(profile)
    val connection = config.connections.find { it.id == id }
        ?: throw RemoteFailure(409, "This add-on is disabled for the account or is no longer available.")
    val assignments = config.profile.assignments.filter { it.connection_id != id && config.connections.any { c -> c.id == it.connection_id } }.toMutableList()
    if (enabled) assignments += ProfileAssignment(id, connection.capabilities)
    call("/api/profiles/${profile.encodeURLPathPart()}/integrations", HttpMethod.Put, buildJsonObject {
        put("revision", config.profile.scope.revision)
        put("browsing_plugin", config.profile.browsing_plugin)
        put("assignments", addonCodec.encodeToJsonElement(assignments))
    })
}

suspend fun RemoteConnection.removeAddon(id: String) {
    call("/api/addons/${addonNumericId(id)}", HttpMethod.Delete)
}

internal fun addonNumericId(id: String): Long = id.removePrefix("addon:").toLongOrNull()
    ?.takeIf { id.startsWith("addon:") && it > 0 } ?: throw RemoteFailure(400, "Invalid add-on identifier.")

suspend fun RemoteConnection.addonLogo(path: String): ByteArray {
    if (!Regex("/api/addons/[1-9][0-9]*/logo(\\?v=[0-9a-f]{1,64})?").matches(path)) throw RemoteFailure(400, "Invalid add-on logo.")
    return bytes(path)
}
