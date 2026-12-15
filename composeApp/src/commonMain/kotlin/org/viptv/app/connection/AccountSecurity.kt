package org.viptv.app.connection

import io.ktor.http.*
import kotlinx.serialization.json.*

data class AccountSecurity(val passwordLogin: Boolean = true, val totpEnabled: Boolean? = null, val passkeys: Int? = null,
    val recoveryCodeSet: Boolean? = null, val recoveryGeneratedAt: Long? = null)

internal const val parentRequiredCode = "parent_required"
internal const val ownerRequiredCode = "owner_required"
internal const val usernameTakenCode = "username_taken"
internal const val usernameChangeLimitedCode = "username_change_limited"
internal const val totpIncorrectCode = "totp_incorrect"
internal const val totpRequiredCode = "totp_required"

internal fun accountSecurity(value: JsonElement?): AccountSecurity? {
    val fields = value as? JsonObject ?: return null
    fun primitive(name: String) = fields[name] as? JsonPrimitive
    return AccountSecurity(
        passwordLogin = primitive("password_login")?.booleanOrNull
            ?: primitive("password_login_disabled")?.booleanOrNull?.not()
            ?: true,
        totpEnabled = primitive("totp_enabled")?.booleanOrNull,
        passkeys = primitive("passkeys")?.intOrNull,
        recoveryCodeSet = primitive("recovery_code_set")?.booleanOrNull,
        recoveryGeneratedAt = primitive("recovery_generated_at")?.longOrNull)
}

internal enum class DisplayNameProblem(val message: String) {
    Empty("Enter a display name."), TooLong("Use at most 80 characters.")
}

internal fun displayNameProblem(value: String): DisplayNameProblem? = value.trim().let { name ->
    when {
        name.isEmpty() -> DisplayNameProblem.Empty
        name.encodeToByteArray().size > 80 -> DisplayNameProblem.TooLong
        else -> null
    }
}

internal enum class UsernameProblem(val message: String) {
    Empty("Enter a username."), Characters("Use letters, numbers, or . _ - @ only."), TooLong("Use at most 80 characters.")
}

internal fun normalizedUsername(value: String): String = value.trim().lowercase()

internal fun usernameProblem(value: String): UsernameProblem? = normalizedUsername(value).let { name ->
    when {
        name.isEmpty() -> UsernameProblem.Empty
        name.any { it !in 'a'..'z' && it !in '0'..'9' && it !in "._-@" } -> UsernameProblem.Characters
        name.encodeToByteArray().size > 80 -> UsernameProblem.TooLong
        else -> null
    }
}

private val accountSecurityCodec = Json { ignoreUnknownKeys = true }

internal suspend fun RemoteConnection.updateAccount(name: String? = null, username: String? = null): AccountIdentity {
    val value = credentialCall("/api/auth/account", buildJsonObject {
        name?.let { put("name", it.trim()) }
        username?.let { put("username", normalizedUsername(it)) }
    }, HttpMethod.Patch)
    val account = value["account"]?.takeUnless { it is JsonNull }
        ?: throw RemoteFailure(502, "The server did not provide account information.")
    return accountSecurityCodec.decodeFromJsonElement<AccountIdentity>(account)
}

internal suspend fun RemoteConnection.stepUp(password: String, code: String?) {
    credentialCall("/api/auth/step-up", buildJsonObject {
        put("password", password)
        code?.takeIf { it.isNotEmpty() }?.let { put("code", it) }
    })
}

internal suspend fun RemoteConnection.newRecoveryCode(): RecoveryKit =
    recoveryKit(credentialCall("/api/auth/recovery-codes", buildJsonObject { }), recovered = false)

data class AdminServerSettings(val registrationEnabled: Boolean)

internal suspend fun RemoteConnection.adminSettings(): AdminServerSettings? {
    val value = try { call("/api/auth/admin/settings").jsonObject }
    catch (failure: RemoteFailure) {
        if (failure.status == 404 || failure.status == 403) return null
        throw failure
    }
    val enabled = value["registration_enabled"]?.jsonPrimitive?.booleanOrNull
        ?: throw RemoteFailure(502, "The server did not provide server settings.")
    return AdminServerSettings(registrationEnabled = enabled)
}

internal suspend fun RemoteConnection.updateAdminSettings(registrationEnabled: Boolean): AdminServerSettings {
    val value = credentialCall("/api/auth/admin/settings", buildJsonObject {
        put("registration_enabled", registrationEnabled)
    }, HttpMethod.Patch)
    val enabled = value["registration_enabled"]?.jsonPrimitive?.booleanOrNull
        ?: throw RemoteFailure(502, "The server did not provide server settings.")
    return AdminServerSettings(registrationEnabled = enabled)
}
