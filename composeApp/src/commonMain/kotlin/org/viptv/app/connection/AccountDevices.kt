package org.viptv.app.connection

import io.ktor.http.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class AccountIdentity(val id: String, val username: String, val name: String, val role: String,
    @kotlinx.serialization.Transient val security: AccountSecurity? = null)
@Serializable
data class AccountDevice(val id: String, val name: String, val kind: String, val created_at: Long,
    val current: Boolean, val can_sign_out: Boolean, val origin: String? = null, val client: String? = null,
    val last_active_at: Long? = null, val profile_id: String? = null, val profile_name: String? = null,
    val can_rename: Boolean? = null)
@Serializable
data class AccountDevices(val account: AccountIdentity, val devices: List<AccountDevice>, val can_sign_out_all: Boolean,
    val can_sign_out_others: Boolean? = null)

internal const val DEVICE_NAME_LIMIT = 80

internal fun cleanDeviceName(typed: String): String = typed.filterNot(Char::isISOControl).take(DEVICE_NAME_LIMIT)

private val accountCodec = Json { ignoreUnknownKeys = true }
internal val RemoteFailure.deviceListUnavailable: Boolean get() = status == 403 || status == 404
internal suspend fun RemoteConnection.accountDevices(): AccountDevices {
    return try { accountCodec.decodeFromJsonElement<AccountDevices>(call("/api/account/devices")) }
    catch (failure: RemoteFailure) {
        if (failure.status == 404) throw RemoteFailure(404, "Update the server to manage devices here.", failure.code, failure.body)
        throw failure
    }
}
internal suspend fun RemoteConnection.renameDevice(id: String, name: String): AccountDevice {
    check(ownAccountManagementEnabled) { "Manage devices through the server web dashboard." }
    require(id.isNotBlank() && id.length <= 128)
    val trimmed = cleanDeviceName(name).trim()
    require(trimmed.isNotEmpty())
    val value = call("/api/account/devices/${id.encodeURLPathPart()}", HttpMethod.Patch, buildJsonObject { put("name", trimmed) })
    return accountCodec.decodeFromJsonElement<AccountDevice>(value.jsonObject.getValue("device"))
}
internal suspend fun RemoteConnection.signOutDevice(id: String) {
    check(ownAccountManagementEnabled) { "Manage devices through the server web dashboard." }
    require(id.isNotBlank() && id.length <= 128)
    call("/api/account/devices/${id.encodeURLPathPart()}", HttpMethod.Delete)
}
internal suspend fun RemoteConnection.signOutOtherDevices() {
    check(ownAccountManagementEnabled) { "Manage devices through the server web dashboard." }
    call("/api/account/devices/sign-out-others", HttpMethod.Post, buildJsonObject {})
}
internal suspend fun RemoteConnection.signOutAllDevices() {
    check(ownAccountManagementEnabled) { "Manage devices through the server web dashboard." }
    call("/api/account/devices", HttpMethod.Delete)
}
