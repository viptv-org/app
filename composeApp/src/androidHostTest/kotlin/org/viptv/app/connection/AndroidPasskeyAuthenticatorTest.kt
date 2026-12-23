package org.viptv.app.connection

import android.app.Activity
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PasswordCredential
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialInterruptedException
import androidx.credentials.exceptions.CreateCredentialNoCreateOptionException
import androidx.credentials.exceptions.CreateCredentialProviderConfigurationException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.CreateCredentialUnsupportedException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.domerrors.AbortError
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val SECRET = "made-up-challenge-value"
private val creation = parse("""{"rp":{"id":"watch.example","name":"VIPTV"},"user":{"id":"AQ","name":"made-up","displayName":"Made Up"},
    "challenge":"$SECRET","pubKeyCredParams":[{"type":"public-key","alg":-7}],"excludeCredentials":[],"extensions":{"credProps":true},
    "authenticatorSelection":{"residentKey":"required","userVerification":"required"},"somethingNew":[1,{"kept":null}]}""")
private val request = parse("""{"challenge":"$SECRET","rpId":"watch.example","allowCredentials":[],"userVerification":"required","timeout":300000}""")
private const val ANSWER = """{"id":"cred","rawId":"cred","type":"public-key","authenticatorAttachment":"platform",
    "response":{"clientDataJSON":"e30","transports":["internal","hybrid"]},"clientExtensionResults":{"credProps":{"rk":true}}}"""

private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36])
class AndroidPasskeyAuthenticatorTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private fun authenticator(manager: FakeCredentialManager, provider: Boolean = true) =
        AndroidPasskeyAuthenticator { credentialHost(activity, manager, provider) }

    @Test fun theServersOptionsAndTheAnswerPassThroughUnchanged() = runBlocking {
        val manager = FakeCredentialManager(
            onCreate = { CreatePublicKeyCredentialResponse(ANSWER) },
            onGet = { GetCredentialResponse(PublicKeyCredential(ANSWER)) },
        )
        val passkeys = authenticator(manager)
        assertTrue(passkeys.available)
        assertEquals(parse(ANSWER), passkeys.create(creation))
        assertEquals(parse(ANSWER), passkeys.get(request))
        assertEquals(creation, parse((manager.created.single() as CreatePublicKeyCredentialRequest).requestJson))
        val option = manager.asked.single().credentialOptions.single() as GetPublicKeyCredentialOption
        assertEquals(request, parse(option.requestJson))
        assertTrue(manager.contexts.all { it === activity }, "the sheet needs the activity on screen")
    }

    @Test fun everyFailedCreationEndsInItsOwnState() {
        val outcomes = listOf<Pair<Exception, KClass<out Exception>>>(
            CreateCredentialCancellationException(SECRET) to PasskeyCancelled::class,
            CreatePublicKeyCredentialDomException(NotAllowedError(), SECRET) to PasskeyCancelled::class,
            CreatePublicKeyCredentialDomException(AbortError(), SECRET) to PasskeyCancelled::class,
            CreatePublicKeyCredentialDomException(InvalidStateError(), SECRET) to PasskeyAlreadyOnDevice::class,
            CreatePublicKeyCredentialDomException(SecurityError(), SECRET) to PasskeyFailed::class,
            CreateCredentialNoCreateOptionException(SECRET) to PasskeyProviderMissing::class,
            CreateCredentialProviderConfigurationException(SECRET) to PasskeyProviderMissing::class,
            CreateCredentialUnsupportedException(SECRET) to PasskeyProviderMissing::class,
            CreateCredentialInterruptedException(SECRET) to PasskeyFailed::class,
            CreateCredentialUnknownException(SECRET) to PasskeyFailed::class,
            IllegalArgumentException(SECRET) to PasskeyFailed::class,
        )
        for ((thrown, expected) in outcomes)
            assertOutcome(thrown, expected) { authenticator(FakeCredentialManager(onCreate = { throw thrown })).create(creation) }
    }

    @Test fun everyFailedSignInEndsInItsOwnState() {
        val outcomes = listOf<Pair<Exception, KClass<out Exception>>>(
            GetCredentialCancellationException(SECRET) to PasskeyCancelled::class,
            GetPublicKeyCredentialDomException(NotAllowedError(), SECRET) to PasskeyCancelled::class,
            GetPublicKeyCredentialDomException(AbortError(), SECRET) to PasskeyCancelled::class,
            GetPublicKeyCredentialDomException(SecurityError(), SECRET) to PasskeyFailed::class,
            NoCredentialException(SECRET) to PasskeyNotOnDevice::class,
            GetCredentialProviderConfigurationException(SECRET) to PasskeyProviderMissing::class,
            GetCredentialUnsupportedException(SECRET) to PasskeyProviderMissing::class,
            GetCredentialInterruptedException(SECRET) to PasskeyFailed::class,
            GetCredentialUnknownException(SECRET) to PasskeyFailed::class,
        )
        for ((thrown, expected) in outcomes)
            assertOutcome(thrown, expected) { authenticator(FakeCredentialManager(onGet = { throw thrown })).get(request) }
    }

    private fun assertOutcome(thrown: Exception, expected: KClass<out Exception>, act: suspend () -> Unit) {
        val failure = assertFailsWith<Exception> { runBlocking { act() } }
        assertEquals(expected.java, failure.javaClass, "${thrown.javaClass}")
        assertNull(failure.cause)
        assertFalse(SECRET in failure.stackTraceToString(), "a crash report must not carry the request")
    }

    @Test fun anAnswerThatIsNotAPasskeyIsAFailure() {
        val password = FakeCredentialManager(onGet = { GetCredentialResponse(PasswordCredential("made-up", "a made-up password")) })
        assertOutcome(IllegalStateException(), PasskeyFailed::class) { authenticator(password).get(request) }
        val broken = FakeCredentialManager(onGet = { GetCredentialResponse(PublicKeyCredential("""{"id":"$SECRET","response":[]}""")) })
        runBlocking { assertEquals(SECRET, authenticator(broken).get(request).getValue("id").toString().trim('"')) }
    }

    @Test fun leavingThePageStopsTheRequestInsteadOfReportingAFailure() {
        val gone = FakeCredentialManager(onGet = { throw CancellationException("gone") })
        assertFailsWith<CancellationException> { runBlocking { authenticator(gone).get(request) } }
    }

    @Test fun withoutAProviderOrOutsideThePhoneAppThereIsNoPasskeyAction() {
        val manager = FakeCredentialManager()
        val passkeys = authenticator(manager, provider = false)
        assertFalse(passkeys.available)
        assertFailsWith<PasskeyProviderMissing> { runBlocking { passkeys.get(request) } }
        assertFailsWith<PasskeyProviderMissing> { runBlocking { passkeys.create(creation) } }
        assertTrue(manager.asked.isEmpty() && manager.created.isEmpty())
        assertFalse(AndroidPasskeyAuthenticator { null }.available, "a TV never attaches a host")
    }

    @Test @Config(sdk = [26]) fun android8HasNoPasskeyAction() =
        assertFalse(authenticator(FakeCredentialManager()).available)

    @Test fun theSuggestedNameIsTheDevice() {
        val name = authenticator(FakeCredentialManager()).suggestedName()
        assertEquals(deviceDisplayName().take(64), name)
        assertTrue(name.isNotBlank())
    }
}
