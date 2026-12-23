package org.viptv.app.connection

import android.app.Activity
import android.content.ComponentName
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.view.autofill.AutofillManager
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CreatePasswordResponse
import androidx.credentials.exceptions.CreateCredentialCancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.viptv.app.components.RecordingAutofillManager
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [RecordingAutofillManager::class])
class AndroidPasswordSaverTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val typed = TypedPassword("made-up", "a made-up password")

    @Before fun reset() {
        RecordingAutofillManager.start()
        AutofilledPassword.remember("something else")
    }

    private fun autofill(enabled: Boolean): AutofillManager =
        activity.getSystemService(AutofillManager::class.java).also { shadowOf(it).setEnabled(enabled) }

    private fun save(manager: FakeCredentialManager, provider: Boolean, autofill: Boolean, formOpen: Boolean = true) =
        AndroidPasswordSaver({ credentialHost(activity, manager, provider, autofill(autofill)) }, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
            .accepted(typed, formOpen)

    private fun assertAsked(manager: FakeCredentialManager) {
        val request = manager.created.single() as CreatePasswordRequest
        assertEquals("made-up" to "a made-up password", request.id to request.password)
        assertTrue(RecordingAutofillManager.ended.isEmpty())
    }

    @Test @Config(sdk = [35, 36]) fun aPasswordManagerIsAskedDirectlyFromAndroid14() {
        val manager = FakeCredentialManager(onCreate = { CreatePasswordResponse() })
        save(manager, provider = true, autofill = true)
        assertAsked(manager)
    }

    @Test @Config(sdk = [26, 28]) fun belowAndroid14TheOpenFormGoesToTheAutofillService() {
        val manager = FakeCredentialManager()
        save(manager, provider = true, autofill = true)
        assertTrue(manager.created.isEmpty())
        assertEquals(listOf("commit"), RecordingAutofillManager.ended)
    }

    @Test @Config(sdk = [36]) fun anAutofillServiceAloneStillSaves() {
        val manager = FakeCredentialManager()
        save(manager, provider = false, autofill = true)
        assertTrue(manager.created.isEmpty())
        assertEquals(listOf("commit"), RecordingAutofillManager.ended)
    }

    @Test @Config(sdk = [26, 28]) fun belowAndroid14GoogleIsAskedWithoutAnAutofillServiceOrAForm() {
        for ((autofill, formOpen) in listOf(false to true, true to false)) {
            val manager = FakeCredentialManager(onCreate = { CreatePasswordResponse() })
            save(manager, provider = true, autofill, formOpen)
            assertAsked(manager)
        }
    }

    @Test @Config(sdk = [36]) fun aPasswordTheManagerFilledInIsNotOfferedAgain() {
        AutofilledPassword.remember(typed.password)
        val manager = FakeCredentialManager()
        save(manager, provider = true, autofill = true)
        assertTrue(manager.created.isEmpty())
        assertTrue(RecordingAutofillManager.ended.isEmpty())
    }

    @Test @Config(sdk = [36]) fun theSamePasswordTypedAtALaterSignInIsOffered() {
        AutofilledPassword.remember(typed.password)
        save(FakeCredentialManager(), provider = true, autofill = true)
        val manager = FakeCredentialManager(onCreate = { CreatePasswordResponse() })
        save(manager, provider = true, autofill = true)
        assertAsked(manager)
    }

    @Test @Config(sdk = [36]) fun aFillReplacedByTypingIsOffered() {
        AutofilledPassword.remember("an older password")
        val manager = FakeCredentialManager(onCreate = { CreatePasswordResponse() })
        save(manager, provider = true, autofill = true)
        assertAsked(manager)
    }

    @Test @Config(sdk = [36]) fun anOpenRefusedOrBrokenPromptNeverReachesSignIn() {
        for (onCreate in listOf<suspend () -> Nothing>({ awaitCancellation() }, { throw CreateCredentialCancellationException() }, { error("broken") }))
            save(FakeCredentialManager(onCreate = { onCreate() }), provider = true, autofill = false)
        AndroidPasswordSaver({ CredentialHost(activity, { error("no manager") }, { error("no provider") }, null) },
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)).accepted(typed, formOpen = true)
        AndroidPasswordSaver({ null }).accepted(typed, formOpen = true)
    }

    @Test @Config(sdk = [35, 36]) fun aProviderIsAnInstalledCredentialServiceFromAndroid14() {
        assertFalse(credentialProviderInstalled(activity), "no credential feature and no Google Play services")
        val packages = shadowOf(activity.packageManager)
        packages.setSystemFeature(PackageManager.FEATURE_CREDENTIALS, true)
        assertFalse(credentialProviderInstalled(activity))
        val service = ComponentName("org.example.passwords", "org.example.passwords.Provider")
        packages.addServiceIfNotPresent(service)
        packages.addIntentFilterForService(service, IntentFilter("android.service.credentials.CredentialProviderService"))
        assertTrue(credentialProviderInstalled(activity))
    }

    @Test @Config(sdk = [26, 28]) fun aDeviceWithoutGooglePlayServicesHasNoProvider() =
        assertFalse(credentialProviderInstalled(activity))
}
