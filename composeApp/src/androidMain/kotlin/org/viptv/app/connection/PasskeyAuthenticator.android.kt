package org.viptv.app.connection

import android.os.Build
import androidx.credentials.CreateCredentialResponse
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialNoCreateOptionException
import androidx.credentials.exceptions.CreateCredentialProviderConfigurationException
import androidx.credentials.exceptions.CreateCredentialUnsupportedException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.domerrors.AbortError
import androidx.credentials.exceptions.domerrors.DomError
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal actual fun platformPasskeyAuthenticator(): PasskeyAuthenticator = AndroidPasskeyAuthenticator { AndroidCredentials.host }

internal class AndroidPasskeyAuthenticator(private val host: () -> CredentialHost?) : PasskeyAuthenticator {
    override val available: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && host()?.hasProvider == true

    override suspend fun create(publicKey: JsonObject): JsonObject = answer { host ->
        val created: CreateCredentialResponse =
            createCredential(host.activity, CreatePublicKeyCredentialRequest(publicKey.toString()))
        (created as CreatePublicKeyCredentialResponse).registrationResponseJson
    }

    override suspend fun get(publicKey: JsonObject, conditional: Boolean): JsonObject = answer { host ->
        val chosen = getCredential(host.activity, GetCredentialRequest(listOf(GetPublicKeyCredentialOption(publicKey.toString()))))
        (chosen.credential as PublicKeyCredential).authenticationResponseJson
    }

    override fun suggestedName(): String = deviceDisplayName().take(64)

    private suspend fun answer(ask: suspend CredentialManager.(CredentialHost) -> String): JsonObject {
        val owner = host()?.takeIf { available } ?: throw PasskeyProviderMissing()
        return withContext(Dispatchers.Main.immediate) {
            try { Json.parseToJsonElement(owner.manager.ask(owner)).jsonObject }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { throw passkeyFailure(failure) }
        }
    }
}

// The original failure can quote the request or the response, so none of it travels on.
internal fun passkeyFailure(failure: Exception): Exception = when (failure) {
    is CreateCredentialCancellationException, is GetCredentialCancellationException -> PasskeyCancelled()
    is NoCredentialException -> PasskeyNotOnDevice()
    is CreateCredentialNoCreateOptionException, is CreateCredentialProviderConfigurationException, is CreateCredentialUnsupportedException,
    is GetCredentialProviderConfigurationException, is GetCredentialUnsupportedException -> PasskeyProviderMissing()
    is CreatePublicKeyCredentialDomException -> domFailure(failure.domError)
    is GetPublicKeyCredentialDomException -> domFailure(failure.domError)
    else -> PasskeyFailed()
}

private fun domFailure(error: DomError): Exception = when (error) {
    is AbortError, is NotAllowedError -> PasskeyCancelled()
    is InvalidStateError -> PasskeyAlreadyOnDevice()
    else -> PasskeyFailed()
}
