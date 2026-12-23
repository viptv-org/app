package org.viptv.app.connection

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.serialization.json.JsonObject

interface PasskeyAuthenticator {
    val available: Boolean
    suspend fun create(publicKey: JsonObject): JsonObject
    suspend fun get(publicKey: JsonObject, conditional: Boolean = false): JsonObject
    suspend fun conditionalAvailable(): Boolean = false
    fun cancelPending() {}
    fun suggestedName(): String = "Passkey"
}

class PasskeyCancelled : Exception("The passkey prompt was closed.")
class PasskeyAlreadyOnDevice : Exception("This device already has a passkey for your account.")
open class PasskeyFailed(message: String = "The passkey could not be used.") : Exception(message)
class PasskeyNotOnDevice : PasskeyFailed(passkeyNotOnDeviceMessage)
class PasskeyProviderMissing : PasskeyFailed(passkeyProviderMissingMessage)

internal fun PasskeyFailed.shown(otherwise: String): String = when (this) {
    is PasskeyNotOnDevice -> passkeyNotOnDeviceMessage
    is PasskeyProviderMissing -> passkeyProviderMissingMessage
    else -> otherwise
}

object NoPasskeyAuthenticator : PasskeyAuthenticator {
    override val available = false
    override suspend fun create(publicKey: JsonObject): JsonObject = throw PasskeyFailed()
    override suspend fun get(publicKey: JsonObject, conditional: Boolean): JsonObject = throw PasskeyFailed()
}

internal expect fun platformPasskeyAuthenticator(): PasskeyAuthenticator

val LocalPasskeyAuthenticator = staticCompositionLocalOf { platformPasskeyAuthenticator() }
