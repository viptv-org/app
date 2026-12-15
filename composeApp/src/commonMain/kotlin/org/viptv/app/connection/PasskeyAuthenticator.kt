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
class PasskeyFailed(message: String = "The passkey could not be used.") : Exception(message)

object NoPasskeyAuthenticator : PasskeyAuthenticator {
    override val available = false
    override suspend fun create(publicKey: JsonObject): JsonObject = throw PasskeyFailed()
    override suspend fun get(publicKey: JsonObject, conditional: Boolean): JsonObject = throw PasskeyFailed()
}

internal expect fun platformPasskeyAuthenticator(): PasskeyAuthenticator

val LocalPasskeyAuthenticator = staticCompositionLocalOf { platformPasskeyAuthenticator() }
