package org.viptv.app.connection

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.autofill.AutofillManager
import androidx.credentials.CredentialManager
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

object AndroidCredentials {
    @Volatile internal var host: CredentialHost? = null
        private set

    fun attach(activity: Activity) { host = CredentialHost(activity) }
    fun detach(activity: Activity) { if (host?.activity === activity) host = null }
}

internal class CredentialHost(
    val activity: Activity,
    findManager: () -> CredentialManager = { CredentialManager.create(activity) },
    findProvider: () -> Boolean = { credentialProviderInstalled(activity) },
    private val autofill: AutofillManager? = activity.getSystemService(AutofillManager::class.java),
) {
    val manager: CredentialManager by lazy(findManager)
    val hasProvider: Boolean by lazy { runCatching(findProvider).getOrDefault(false) }

    // Below Android 14 Google's sheet skips a password the autofill service can save, so the open form is handed to that service.
    fun savesThroughAutofill(): Boolean = (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || !hasProvider) && autofill?.isEnabled == true
    fun commitAutofill() { autofill?.commit() }
}

private val credentialServices = listOf(
    "android.service.credentials.CredentialProviderService",
    "android.service.credentials.system.CredentialProviderService",
)
private const val playServicesWithPasskeys = 230815045

internal fun credentialProviderInstalled(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && context.packageManager.hasSystemFeature(PackageManager.FEATURE_CREDENTIALS))
        credentialServices.any { context.packageManager.queryIntentServices(Intent(it), 0).isNotEmpty() }
    else GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context, playServicesWithPasskeys) == ConnectionResult.SUCCESS
