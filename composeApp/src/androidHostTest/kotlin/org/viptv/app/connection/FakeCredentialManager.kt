package org.viptv.app.connection

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.os.CancellationSignal
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CreateCredentialRequest
import androidx.credentials.CreateCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.PrepareGetCredentialResponse
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialException
import java.util.concurrent.Executor
import org.viptv.app.RecordedList

internal class FakeCredentialManager(
    private val onCreate: suspend (CreateCredentialRequest) -> CreateCredentialResponse = { error("unused") },
    private val onGet: suspend (GetCredentialRequest) -> GetCredentialResponse = { error("unused") },
) : CredentialManager {
    val created = RecordedList<CreateCredentialRequest>()
    val asked = RecordedList<GetCredentialRequest>()
    val contexts = RecordedList<Context>()

    override suspend fun createCredential(context: Context, request: CreateCredentialRequest): CreateCredentialResponse {
        contexts += context
        created += request
        return onCreate(request)
    }
    override suspend fun getCredential(context: Context, request: GetCredentialRequest): GetCredentialResponse {
        contexts += context
        asked += request
        return onGet(request)
    }

    override fun getCredentialAsync(context: Context, request: GetCredentialRequest, cancellationSignal: CancellationSignal?, executor: Executor,
        callback: CredentialManagerCallback<GetCredentialResponse, GetCredentialException>) = error("unused")
    override fun getCredentialAsync(context: Context, pendingGetCredentialHandle: PrepareGetCredentialResponse.PendingGetCredentialHandle,
        cancellationSignal: CancellationSignal?, executor: Executor,
        callback: CredentialManagerCallback<GetCredentialResponse, GetCredentialException>) = error("unused")
    override fun prepareGetCredentialAsync(request: GetCredentialRequest, cancellationSignal: CancellationSignal?, executor: Executor,
        callback: CredentialManagerCallback<PrepareGetCredentialResponse, GetCredentialException>) = error("unused")
    override fun createCredentialAsync(context: Context, request: CreateCredentialRequest, cancellationSignal: CancellationSignal?, executor: Executor,
        callback: CredentialManagerCallback<CreateCredentialResponse, CreateCredentialException>) = error("unused")
    override fun clearCredentialStateAsync(request: ClearCredentialStateRequest, cancellationSignal: CancellationSignal?, executor: Executor,
        callback: CredentialManagerCallback<Void?, ClearCredentialException>) = error("unused")
    override fun createSettingsPendingIntent(): PendingIntent = error("unused")
}

internal fun credentialHost(activity: Activity, manager: CredentialManager, provider: Boolean = true,
    autofill: android.view.autofill.AutofillManager? = null) = CredentialHost(activity, { manager }, { provider }, autofill)
