package org.viptv.app.connection

import io.ktor.http.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class ProfileCapabilities(val create: FeatureAvailability, val rename: FeatureAvailability,
    val delete: FeatureAvailability, val avatar: FeatureAvailability, val profile_pin: FeatureAvailability,
    val parent_unlock: FeatureAvailability)
@Serializable
data class ParentAccess(val pin_configured: Boolean, val unlocked: Boolean, val restricted: Boolean)
@Serializable
data class ServerProfile(val id: String, val name: String, val avatar_id: String? = null,
    val avatar_style: String? = null, val avatar_choice: Int? = null, val avatar_url: String? = null,
    val locked: Boolean = false, val is_primary: Boolean = false, val can_delete: Boolean = true, val lock_kind: String? = null, val kids: Boolean = false, val max_age: Int? = null)
@Serializable
data class ProfileManagement(val profiles: List<ServerProfile>, val capabilities: ProfileCapabilities,
    val parent: ParentAccess, val avatar_ids: List<String> = emptyList()) {
    fun cards() = profiles.map { Profile(it.id, it.name, null, it.locked, it.avatar_id, it.can_delete, it.lock_kind,
        it.avatar_style, it.avatar_choice, it.avatar_url) }
    val canManage get() = listOf(capabilities.create, capabilities.rename, capabilities.delete, capabilities.avatar)
        .any { it.availability == "Available" }
}

internal suspend fun RemoteConnection.profileManagement(): ProfileManagement =
    Json { ignoreUnknownKeys = true }.decodeFromJsonElement<ProfileManagement>(call("/api/profiles")).servedFrom(origin)
internal fun ProfileManagement.servedFrom(origin: String) =
    copy(profiles = profiles.map { it.copy(avatar_url = serverPath(it.avatar_url, origin)) })
internal fun serverPath(url: String?, origin: String): String? =
    if (url != null && url.startsWith("/") && !url.startsWith("//")) origin.trimEnd('/') + url else url
internal suspend fun RemoteConnection.createProfile(name: String) {
    call("/api/profiles", HttpMethod.Post, buildJsonObject { put("name", name.trim()) })
}
internal suspend fun RemoteConnection.createProfile(name: String, style: String, choice: Int): String? =
    call("/api/profiles", HttpMethod.Post, buildJsonObject { put("name", name.trim()); put("avatar_style", style); put("avatar_choice", choice) })
        .jsonObject["id"]?.jsonPrimitive?.contentOrNull
internal suspend fun RemoteConnection.completeProfile(id: String, name: String, style: String, choice: Int) {
    call("/api/profiles/${id.encodeURLPathPart()}", HttpMethod.Patch, buildJsonObject {
        put("name", name.trim()); put("avatar_style", style); put("avatar_choice", choice)
    })
}

internal fun profileSetupNeed(identity: JsonObject, resolvedProfiles: List<Profile> = emptyList(),
    management: ProfileManagement? = null): ProfileSetupNeed? {
    val required = identity["profile_setup_required"]?.jsonPrimitive?.booleanOrNull
    val selected = identity["profile_id"]?.jsonPrimitive?.contentOrNull
    val canCreate = management?.capabilities?.create?.availability?.let { it == "Available" } != false
    val emptyAccount = required == null && selected == null && resolvedProfiles.isEmpty() && canCreate
    if (required != true && !emptyAccount) return null
    val incomplete = identity["profiles"]?.jsonArray.orEmpty().map { it.jsonObject }
        .firstOrNull { it["setup_complete"]?.jsonPrimitive?.booleanOrNull == false }
    val account = (identity["account"] as? JsonObject) ?: (identity["user"] as? JsonObject)
    val name = incomplete?.get("name")?.jsonPrimitive?.contentOrNull ?: account?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
    return ProfileSetupNeed(name.trim(), incomplete?.get("id")?.jsonPrimitive?.contentOrNull)
}
internal suspend fun RemoteConnection.renameProfile(id: String, name: String) {
    call("/api/profiles/${id.encodeURLPathPart()}", HttpMethod.Patch, buildJsonObject { put("name", name.trim()) })
}
internal suspend fun RemoteConnection.setProfileAvatar(id: String, style: String, choice: Int) {
    call("/api/profiles/${id.encodeURLPathPart()}", HttpMethod.Patch, buildJsonObject { put("avatar_style", style); put("avatar_choice", choice) })
}
internal suspend fun RemoteConnection.deleteProfile(id: String) {
    call("/api/profiles/${id.encodeURLPathPart()}", HttpMethod.Delete)
}
internal suspend fun RemoteConnection.unlockParent(pin: String) {
    call("/api/parent/unlock", HttpMethod.Post, buildJsonObject { put("pin", pin) })
}
