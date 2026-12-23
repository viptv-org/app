package org.viptv.app.connection

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class AccountPasskey(
    val id: String,
    val name: String,
    val backed_up: Boolean = false,
    val created_at: Long,
    val last_used_at: Long? = null,
)

data class PasskeySecurity(
    val passkeys: List<AccountPasskey>,
    val passwordLogin: Boolean,
    val recoveryCodeSet: Boolean,
    val maxPasskeys: Int = 20,
)

internal const val stepUpRequiredCode = "step_up_required"
internal const val passkeyOnlyCode = "passkey_only"
internal const val lastPasskeyRequiredCode = "last_passkey_required"
internal const val passkeyRequiredCode = "passkey_required"
internal const val recoveryCodeRequiredCode = "recovery_code_required"
internal const val passkeyLimitReachedCode = "passkey_limit_reached"
internal const val passkeyAlreadyRegisteredCode = "passkey_already_registered"
internal const val passkeyNotFoundCode = "passkey_not_found"

interface PasskeyAccount {
    suspend fun security(): PasskeySecurity?
    suspend fun stepUpWithPasskey(authenticator: PasskeyAuthenticator)
    suspend fun register(authenticator: PasskeyAuthenticator, name: String): AccountPasskey
    suspend fun rename(id: String, name: String): AccountPasskey
    suspend fun remove(id: String)
    suspend fun setPasswordLogin(enabled: Boolean, password: String? = null)
}

internal class RemotePasskeyAccount(private val remote: RemoteConnection) : PasskeyAccount {
    private val codec = Json { ignoreUnknownKeys = true }

    override suspend fun security(): PasskeySecurity? {
        val list = try { remote.call("/api/auth/passkeys").jsonObject }
        catch (failure: RemoteFailure) { if (failure.status == 404) return null else throw failure }
        val summary = remote.call("/api/auth/security").jsonObject
        return PasskeySecurity(
            passkeys = list["passkeys"]?.let { codec.decodeFromJsonElement<List<AccountPasskey>>(it) }.orEmpty()
                .sortedByDescending { it.created_at },
            passwordLogin = list.boolean("password_login")
                ?: list.boolean("password_login_disabled")?.not()
                ?: summary.boolean("password_login")
                ?: summary.boolean("password_login_disabled")?.not()
                ?: true,
            recoveryCodeSet = summary.boolean("recovery_code_set") ?: false,
            maxPasskeys = list["max_passkeys"]?.jsonPrimitive?.intOrNull ?: 20,
        )
    }

    override suspend fun stepUpWithPasskey(authenticator: PasskeyAuthenticator) {
        val start = remote.call("/api/auth/passkeys/step-up/start", HttpMethod.Post, buildJsonObject {}).jsonObject
        val credential = authenticator.get(start.getValue("publicKey").jsonObject)
        remote.call("/api/auth/passkeys/step-up/finish", HttpMethod.Post, buildJsonObject {
            put("challenge_id", start.getValue("challenge_id"))
            put("credential", credential)
        })
    }

    override suspend fun register(authenticator: PasskeyAuthenticator, name: String): AccountPasskey {
        val start = remote.call("/api/auth/passkeys/register/start", HttpMethod.Post, buildJsonObject {}).jsonObject
        val credential = authenticator.create(start.getValue("publicKey").jsonObject)
        val finish = remote.call("/api/auth/passkeys/register/finish", HttpMethod.Post, buildJsonObject {
            put("challenge_id", start.getValue("challenge_id"))
            put("name", name)
            put("credential", credential)
        }).jsonObject
        return codec.decodeFromJsonElement(finish.getValue("passkey"))
    }

    override suspend fun rename(id: String, name: String): AccountPasskey {
        val value = remote.call("/api/auth/passkeys/${id.encodeURLPathPart()}", HttpMethod.Patch,
            buildJsonObject { put("name", name) }).jsonObject
        return codec.decodeFromJsonElement(value.getValue("passkey"))
    }

    override suspend fun remove(id: String) {
        remote.call("/api/auth/passkeys/${id.encodeURLPathPart()}", HttpMethod.Delete)
    }

    override suspend fun setPasswordLogin(enabled: Boolean, password: String?) {
        remote.call("/api/auth/password-login", HttpMethod.Put, buildJsonObject {
            put("enabled", enabled)
            password?.let { put("password", it) }
        })
    }

    private fun JsonObject.boolean(key: String) = (get(key) as? JsonPrimitive)?.booleanOrNull
}

internal const val passkeyOnlyMessage = "This account signs in with a passkey."
internal const val passkeyUnknownMessage = "This passkey isn't registered on this server."
internal const val passkeySignInFailedMessage = "Could not sign in with that passkey. Try again."
internal const val passkeyUnsupportedMessage = "This server doesn't support passkeys yet."
internal const val passkeyNotOnDeviceMessage = "There's no passkey for this server on this device."
internal const val passkeyProviderMissingMessage = "Turn on a password manager in Android settings to use passkeys."

internal val RemoteFailure.passkeyUnsupported: Boolean
    get() = status == 404 && code != passkeyNotFoundCode

internal fun validPasskeyName(name: String): String? {
    val trimmed = name.trim()
    return when {
        trimmed.isEmpty() -> "Enter a name."
        trimmed.length > 64 -> "Use at most 64 characters."
        else -> null
    }
}
