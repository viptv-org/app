package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import org.junit.Rule
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.connection.*
import org.viptv.app.features.settings.AccountConfirmations
import org.viptv.app.features.settings.AccountSecurityActions
import org.viptv.app.features.settings.AccountSecurityScreen
import org.viptv.app.features.settings.PasskeySettingsModel
import org.viptv.app.features.settings.SettingsRoute
import org.viptv.app.state.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class AccountSecurityUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val stepUpRequired = RemoteFailure(403, "Confirm it's you to continue.", stepUpRequiredCode)

    private class Fake(var identity: AccountIdentity, passkey: Boolean = false) {
        var passkeyStepUps = 0
        val passkeyFailures = RecordedList<Exception>()
        val names = mutableListOf<String>()
        val usernames = mutableListOf<String>()
        val stepUps = mutableListOf<Pair<String, String?>>()
        val pins = mutableListOf<String>()
        var recoveryCalls = 0
        var steppedUp = false
        var nameFailures = mutableListOf<Exception>()
        var usernameFailures = mutableListOf<Exception>()
        var recoveryFailures = RecordedList<Exception>()
        var stepUpFailures = mutableListOf<Exception>()
        var savedIdentity: AccountIdentity? = null
        var madeKit: RecoveryKit? = null
        var passwordOpened = false
        val actions = AccountSecurityActions(
            saveName = { name ->
                names += name
                nameFailures.removeFirstOrNull()?.let { throw it }
                identity.copy(name = name)
            },
            saveUsername = { username ->
                usernames += username
                usernameFailures.removeFirstOrNull()?.let { throw it }
                identity.copy(username = username)
            },
            makeRecoveryCode = {
                recoveryCalls++
                recoveryFailures.removeFirstOrNull()?.let { throw it }
                recoveryKit(kotlinx.serialization.json.buildJsonObject {
                    put("recovery_codes", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("abcd-efgh-ijkl"))))
                }, recovered = false)
            },
            stepUp = { password, code ->
                stepUps += password to code
                stepUpFailures.removeFirstOrNull()?.let { throw it }
                steppedUp = true
            },
            unlockHousehold = { pins += it },
            nameSaved = { identity = it; savedIdentity = it },
            usernameSaved = { identity = it; savedIdentity = it },
            recoveryCodeMade = { madeKit = it },
            changePassword = { passwordOpened = true },
            passkeyStepUp = if (passkey) ({
                passkeyStepUps++
                passkeyFailures.removeFirstOrNull()?.let { throw it }
                steppedUp = true
            }) else null,
            openPasskeys = { passkeysOpened = true })
        var passkeysOpened = false
    }

    private val owner = AccountIdentity("1", "viewer", "Viewer Name", "owner",
        AccountSecurity(passwordLogin = true, totpEnabled = false, passkeys = 0, recoveryCodeSet = true, recoveryGeneratedAt = null))

    @Test fun thePageDrawsIdentitySignInAndRecoveryGroupsInOrder() {
        val fake = Fake(owner)
        ui(fake, width = 1280) { ui ->
            val texts = ui.texts()
            val order = listOf("IDENTITY", "SIGN-IN", "RECOVERY").map { label -> texts.indexOfFirst { it == label } }
            assertTrue(order.all { it >= 0 } && order == order.sorted(), "groups in order: $texts")
            assertTrue(ui.has("Display name Viewer Name"))
            assertTrue(ui.has("Username You sign in with this. @viewer"))
            assertTrue(ui.has("Role Owner"))
            assertFalse(ui.clickable("Role"), "Role is read-only")
            assertTrue(ui.has("Password On"))
            assertTrue(ui.has("Recovery code Resets your password if you can't sign in. Saved"))
            ui.click("Password")
            assertTrue(fake.passwordOpened)
        }
    }

    @Test fun displayNameSavesTrimmedWithoutAStepUpAndKeepsSaveDisabledWhileARuleIsBroken() {
        val fake = Fake(owner)
        ui(fake) { ui ->
            ui.click("Display name")
            assertTrue(ui.has("Up to 80 characters."))
            assertTrue(ui.disabled("Save"), "unchanged name keeps Save disabled")
            ui.type("Display name", "   ")
            assertTrue(ui.has("Enter a display name.")); assertTrue(ui.disabled("Save"))
            ui.type("Display name", "é".repeat(40) + "a")
            assertTrue(ui.has("Use at most 80 characters.")); assertTrue(ui.disabled("Save"))
            ui.type("Display name", "  Ana  ")
            assertFalse(ui.disabled("Save"))
            ui.click("Save")
            ui.await("the name saved") { fake.savedIdentity != null }
            assertEquals(listOf("Ana"), fake.names)
            assertTrue(fake.stepUps.isEmpty(), "a display name needs no step-up")
            assertFalse(ui.has("Up to 80 characters."), "the editor closes")
        }
    }

    @Test fun aFailedDisplayNameKeepsTheEditorAndTheTypedValue() {
        val fake = Fake(owner).apply { nameFailures += RemoteFailure(500, "boom") }
        ui(fake) { ui ->
            ui.click("Display name")
            ui.type("Display name", "Ana")
            ui.click("Save")
            ui.await("the failure line") { ui.has("Could not save your display name. Try again.") }
            assertTrue(ui.fieldValue("Display name") == "Ana")
            ui.click("Save")
            ui.await("the retried save") { fake.savedIdentity != null }
            assertEquals(listOf("Ana", "Ana"), fake.names)
        }
    }

    @Test fun usernameIsLowercasedConfirmedSteppedUpAndResentOnce() {
        val fake = Fake(owner).apply { usernameFailures += stepUpRequired }
        ui(fake) { ui ->
            ui.click("Username")
            ui.type("Username", "Ana B")
            assertTrue(ui.has("Use letters, numbers, or . _ - @ only.")); assertTrue(ui.disabled("Save"))
            ui.type("Username", "Ana.B")
            assertEquals("ana.b", ui.fieldValue("Username"))
            ui.click("Save")
            assertTrue(ui.has("Change your username?"))
            assertTrue(ui.has("You'll sign in as @ana.b from now on. Devices already signed in stay signed in."))
            ui.click("Change username")
            ui.await("the step-up dialog") { ui.has("Confirm it's you") }
            assertTrue(ui.has("Enter your password to continue."))
            assertFalse(ui.hasPrefix("Authentication code"), "no code field while 2FA is off")
            ui.type("Password", "secret-password")
            ui.click("Continue")
            ui.await("the username saved") { fake.savedIdentity != null }
            assertEquals(listOf<Pair<String, String?>>("secret-password" to null), fake.stepUps)
            assertEquals(listOf("ana.b", "ana.b"), fake.usernames, "the write is re-sent exactly once")
            assertEquals("ana.b", fake.savedIdentity?.username)
        }
    }

    @Test fun aTakenUsernameStaysOnTheFieldAndTheLimitReadsItsOwnLine() {
        val fake = Fake(owner).apply {
            usernameFailures += RemoteFailure(409, "taken", usernameTakenCode)
            usernameFailures += RemoteFailure(429, "limited", usernameChangeLimitedCode)
        }
        ui(fake) { ui ->
            ui.click("Username")
            ui.type("Username", "taken")
            ui.click("Save"); ui.click("Change username")
            ui.await("the taken error") { ui.has("That username is taken.") }
            assertEquals("taken", ui.fieldValue("Username"))
            ui.type("Username", "fresh")
            assertFalse(ui.has("That username is taken."))
            ui.click("Save"); ui.click("Change username")
            ui.await("the limit line") { ui.has("You've changed your username recently. Try again tomorrow.") }
            assertNull(fake.savedIdentity)
        }
    }

    @Test fun stepUpWithTwoFactorAsksForTheCodeAndKeepsThePasswordAfterAWrongCode() {
        val fake = Fake(owner.copy(security = owner.security!!.copy(totpEnabled = true))).apply {
            recoveryFailures += stepUpRequired
            stepUpFailures += RemoteFailure(400, "wrong", totpIncorrectCode)
        }
        ui(fake) { ui ->
            ui.click("Recovery code")
            assertTrue(ui.has("Make a new recovery code?"))
            ui.click("Make new code")
            ui.await("the step-up dialog") { ui.has("Confirm it's you") }
            ui.type("Password", "secret-password")
            ui.type("Authentication code", "12 34-5x")
            assertEquals("", ui.fieldValue("Authentication code"), "letters are refused")
            ui.type("Authentication code", "12 34-56")
            ui.await("the wrong-code line") { ui.has("That code is not correct. Try again.") }
            assertEquals(listOf<Pair<String, String?>>("secret-password" to "123456"), fake.stepUps, "six digits submit on their own")
            assertEquals("", ui.fieldValue("Authentication code"))
            ui.type("Authentication code", "654321")
            ui.await("the new code") { fake.madeKit != null }
            assertEquals("secret-password" to "654321", fake.stepUps.last(), "the password stays after a wrong code")
            assertEquals(2, fake.recoveryCalls)
            assertEquals(listOf("abcd-efgh-ijkl"), fake.madeKit?.codes)
        }
    }

    @Test fun stepUpErrorsClearThePasswordAndCancelSendsNothing() {
        val fake = Fake(owner).apply {
            recoveryFailures += stepUpRequired
            stepUpFailures += RemoteFailure(400, "That password is not correct.", passwordIncorrectCode)
            stepUpFailures += RemoteFailure(429, "Too many")
        }
        ui(fake) { ui ->
            ui.click("Recovery code"); ui.click("Make new code")
            ui.await("the step-up dialog") { ui.has("Confirm it's you") }
            ui.type("Password", "wrong"); ui.click("Continue")
            ui.await("the wrong-password line") { ui.has("That password is not correct.") }
            assertEquals("", ui.fieldValue("Password"))
            ui.type("Password", "again"); ui.click("Continue")
            ui.await("the rate-limit line") { ui.has("Too many attempts. Wait a minute and try again.") }
            ui.click("Cancel")
            assertFalse(ui.has("Confirm it's you"))
            assertEquals(1, fake.recoveryCalls, "a cancelled step-up never re-sends the write")
            assertNull(fake.madeKit)
            assertFalse(ui.has("Could not make a new recovery code. Your current code still works."), "cancel shows nothing")
        }
    }

    @Test fun aFailedRecoveryCodeSaysTheCurrentCodeStillWorks() {
        val fake = Fake(owner).apply { recoveryFailures += RemoteFailure(500, "boom") }
        ui(fake) { ui ->
            ui.click("Recovery code"); ui.click("Make new code")
            ui.await("the failure line") { ui.has("Could not make a new recovery code. Your current code still works.") }
            ui.click("Recovery code"); ui.click("Make new code")
            ui.await("the new code") { fake.madeKit != null }
        }
    }

    @Test fun householdPinRefusalAsksForThePinAndRetries() {
        val fake = Fake(owner).apply { nameFailures += RemoteFailure(403, "parent", parentRequiredCode) }
        ui(fake) { ui ->
            ui.click("Display name"); ui.type("Display name", "Ana"); ui.click("Save")
            ui.await("the household PIN step") { ui.has("Change your display name") }
            assertTrue(ui.has("Enter the household PIN to change this account."))
            ui.type("Household PIN", "1234"); ui.click("Continue")
            ui.await("the name saved") { fake.savedIdentity != null }
            assertEquals(listOf("1234"), fake.pins)
            assertEquals(listOf("Ana", "Ana"), fake.names)
        }
    }

    @Test fun passkeyOnlyAccountsCannotStepUpHere() {
        val fake = Fake(owner.copy(security = owner.security!!.copy(passwordLogin = false, passkeys = 1)))
        ui(fake) { ui ->
            assertTrue(ui.has("Password Passkey-only sign-in is on. Off"))
            assertFalse(ui.clickable("Password"))
            assertFalse(ui.clickable("Username"))
            assertFalse(ui.clickable("Recovery code"))
            assertTrue(ui.texts().count { it.contains("Confirm with a passkey on the web to change this.") } >= 2)
            assertTrue(ui.clickable("Display name"), "a display name needs no step-up")
        }
    }

    private class Keys(var current: PasskeySecurity) : PasskeyAccount {
        val calls = RecordedList<String>()
        override suspend fun security() = current
        override suspend fun stepUpWithPasskey(authenticator: PasskeyAuthenticator) { calls += "step-up:passkey" }
        override suspend fun register(authenticator: PasskeyAuthenticator, name: String) = AccountPasskey("new", name, created_at = 300)
        override suspend fun rename(id: String, name: String) = current.passkeys.first { it.id == id }.copy(name = name)
        override suspend fun remove(id: String) { calls += "remove:$id" }
        override suspend fun setPasswordLogin(enabled: Boolean, password: String?) { calls += "password-login:$enabled" }
    }

    private class Browser(override val available: Boolean = true) : PasskeyAuthenticator {
        override suspend fun create(publicKey: JsonObject): JsonObject = buildJsonObject {}
        override suspend fun get(publicKey: JsonObject, conditional: Boolean): JsonObject = buildJsonObject {}
        override fun suggestedName() = "Chrome on macOS"
    }

    @Test fun theStepUpOffersAPasskeyWhereThePlatformCanMakeOne() {
        val fake = Fake(owner.copy(security = owner.security!!.copy(passkeys = 1)), passkey = true).apply {
            recoveryFailures += stepUpRequired
            passkeyFailures += PasskeyCancelled()
            passkeyFailures += PasskeyFailed()
        }
        ui(fake) { ui ->
            ui.click("Recovery code"); ui.click("Make new code")
            ui.await("the step-up dialog") { ui.has("Confirm it's you") }
            assertTrue(ui.hasField("Password"))
            ui.click("Use a passkey instead")
            ui.await("the cancelled prompt") { fake.passkeyStepUps == 1 && ui.clickable("Use a passkey instead") }
            assertTrue(ui.has("Confirm it's you"), "a closed passkey prompt keeps the dialog")
            assertFalse(ui.has("That passkey didn't work. Try again or use another."), "and says nothing")
            ui.click("Use a passkey instead")
            ui.await("the passkey failure") { ui.has("That passkey didn't work. Try again or use another.") }
            ui.click("Use a passkey instead")
            ui.await("the new code") { fake.madeKit != null }
            assertTrue(fake.stepUps.isEmpty(), "no password was sent")
            assertEquals(2, fake.recoveryCalls)
        }
    }

    @Test fun passkeyOnlyAccountsConfirmWithAPasskeyAlone() {
        val fake = Fake(owner.copy(security = owner.security!!.copy(passwordLogin = false, passkeys = 1)), passkey = true).apply {
            usernameFailures += stepUpRequired
        }
        ui(fake) { ui ->
            assertTrue(ui.clickable("Username"), "a passkey step-up makes the username editable")
            assertTrue(ui.clickable("Recovery code"))
            ui.click("Username"); ui.type("Username", "ana"); ui.click("Save"); ui.click("Change username")
            ui.await("the step-up dialog") { ui.has("Confirm it's you") }
            assertTrue(ui.has("Use one of your passkeys to continue."))
            assertFalse(ui.hasField("Password"), "no password field on a passkey-only account")
            assertFalse(ui.clickable("Continue"))
            ui.click("Use a passkey")
            ui.await("the username saved") { fake.savedIdentity != null }
            assertEquals(1, fake.passkeyStepUps)
            assertEquals(listOf("ana", "ana"), fake.usernames)
        }
    }

    @Test fun signInListsPasskeysAndThePasskeyOnlySwitch() {
        val keys = Keys(PasskeySecurity(listOf(AccountPasskey("a", "Laptop", created_at = 100), AccountPasskey("b", "Phone", created_at = 120)),
            passwordLogin = true, recoveryCodeSet = true))
        val fake = Fake(owner, passkey = true)
        ui(fake, width = 1280, keys = keys) { ui ->
            val texts = ui.texts()
            val order = listOf("Password On", "Passkeys Sign in with your face, fingerprint or screen lock. 2",
                "Passkey-only sign-in Turn off password sign-in. You'll sign in with a passkey, or your recovery code if you lose them.")
                .map { row -> texts.indexOfFirst { it == row } }
            assertTrue(order.all { it >= 0 } && order == order.sorted(), "Sign-in rows in order: $texts")
            ui.click("Passkeys")
            assertTrue(fake.passkeysOpened)
            ui.click("Passkey-only sign-in")
            assertTrue(ui.has("Turn on passkey-only sign-in?"))
        }
    }

    @Test fun aServerWithoutPasskeyRoutesDrawsNeitherPasskeyRow() {
        val keys = object : PasskeyAccount by Keys(PasskeySecurity(emptyList(), true, true)) { override suspend fun security(): PasskeySecurity? = null }
        ui(Fake(owner), keys = keys) { ui ->
            assertTrue(ui.has("Password On"))
            assertFalse(ui.hasPrefix("Passkeys")); assertFalse(ui.hasPrefix("Passkey-only"))
        }
    }

    @Test fun theTurnOnDialogLinksToANewRecoveryCodeAndComesBack() {
        val keys = Keys(PasskeySecurity(listOf(AccountPasskey("a", "Laptop", created_at = 100)), passwordLogin = true, recoveryCodeSet = true))
        val fake = Fake(owner, passkey = true)
        val shown = mutableStateOf(true)
        ui(fake, width = 1280, keys = keys, shown = shown) { ui ->
            ui.click("Passkey-only sign-in")
            ui.click("Make a new recovery code")
            assertTrue(ui.has("Make a new recovery code?"), "the link opens the recovery flow in the same frame")
            assertFalse(ui.has("Turn on passkey-only sign-in?"))
            ui.click("Cancel")
            assertTrue(ui.has("Turn on passkey-only sign-in?"), "cancelling returns to the dialog")
            ui.click("Make a new recovery code"); ui.click("Make new code")
            ui.await("the new code") { fake.madeKit != null }
            shown.value = false; ui.frames()
            assertFalse(ui.has("Turn on passkey-only sign-in?"), "the dialog stays closed while the code is shown")
            shown.value = true; ui.frames()
            assertTrue(ui.has("Turn on passkey-only sign-in?"), "back on the page the dialog opens again")
            assertTrue(keys.calls.isEmpty(), "nothing was turned on")
        }
    }

    @Test fun ownerSeesServerGroupAllowNewAccountsWithOnAndOffNotes() {
        var allow by mutableStateOf(true)
        val scene = ImageComposeScene(1280, 1400, Density(1f)) {
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                AccountSecurityScreen(owner, false, null, {}, Fake(owner).actions, compact = false,
                    allowNewAccounts = allow, setAllowNewAccounts = { allow = it })
            } }
        }
        try {
            val ui = Ui(scene)
            ui.frames()
            val texts = ui.texts()
            val order = listOf("IDENTITY", "SIGN-IN", "RECOVERY", "SERVER").map { label -> texts.indexOfFirst { it == label } }
            assertTrue(order.all { it >= 0 } && order == order.sorted(), "groups in order: $texts")
            assertTrue(ui.has("Allow new accounts Anyone who can reach this server can create an account."))
            assertEquals(ToggleableState.On, ui.toggleState("Allow new accounts"))
            ui.click("Allow new accounts")
            assertFalse(allow)
            assertTrue(ui.has("Allow new accounts Nobody can create a new account on this server."))
            assertEquals(ToggleableState.Off, ui.toggleState("Allow new accounts"))
        } finally { scene.close() }
    }

    @Test fun allowNewAccountsFlipsInSameFramePersistsAndRevertsOnFailure() {
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val requests = EngineRequests<Pair<HttpMethod, String>>()
        val patchBodies = EngineRequests<String?>()
        var patchGate: CompletableDeferred<Pair<HttpStatusCode, String>>? = null
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val remote = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            requests += request.method to path
            when {
                path == "/api/auth/me" -> respond(
                    """{"account":{"id":"1","username":"viewer","name":"Viewer Name","role":"owner"},"role":"owner","capabilities":{"manage_account":true,"manage_own_account":true}}""",
                    HttpStatusCode.OK, json)
                path == "/api/auth/admin/settings" && request.method == HttpMethod.Get ->
                    respond("""{"registration_enabled":true}""", HttpStatusCode.OK, json)
                path == "/api/auth/admin/settings" && request.method == HttpMethod.Patch -> {
                    patchBodies += (request.body as? TextContent)?.text
                    val (status, body) = requireNotNull(patchGate).await()
                    respond(body, status, json)
                }
                else -> respond("{}", HttpStatusCode.NotFound, json)
            }
        }) { configureTransport() }, browserMode = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1",
                profiles = listOf(Profile("1", "Viewer", null)), settingsPage = SettingsPage(accountSection))
        }
        val scene = ImageComposeScene(1280, 1400, Density(1f)) {
            val state by controller.state.collectAsState()
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(state.mutations, controller::retryMutation)) {
                    SettingsRoute(state, controller, browser = false, television = false, desktop = true)
                }
            } }
        }
        try {
            val ui = Ui(scene)
            ui.await("Allow new accounts loaded") { ui.has("Allow new accounts Anyone who can reach this server can create an account.") }
            assertEquals(ToggleableState.On, ui.toggleState("Allow new accounts"))

            val ok = CompletableDeferred<Pair<HttpStatusCode, String>>()
            patchGate = ok
            ui.click("Allow new accounts")
            assertEquals(ToggleableState.Off, ui.toggleState("Allow new accounts"))
            assertTrue(ui.has("Allow new accounts Nobody can create a new account on this server."))
            ok.complete(HttpStatusCode.OK to """{"registration_enabled":false}""")
            ui.await("PATCH settled") { !controller.state.value.mutations.isPending(ALLOW_NEW_ACCOUNTS_TARGET) }
            assertEquals(ToggleableState.Off, ui.toggleState("Allow new accounts"))
            assertEquals("""{"registration_enabled":false}""", patchBodies.last())

            val fail = CompletableDeferred<Pair<HttpStatusCode, String>>()
            patchGate = fail
            ui.click("Allow new accounts")
            assertEquals(ToggleableState.On, ui.toggleState("Allow new accounts"))
            assertTrue(ui.has("Allow new accounts Anyone who can reach this server can create an account."))
            fail.complete(HttpStatusCode.InternalServerError to """{"error":"boom"}""")
            ui.await("reverted with failure copy") { ui.has("$allowNewAccountsFailed Try again.") }
            assertEquals(ToggleableState.Off, ui.toggleState("Allow new accounts"))
            assertTrue(ui.has("Allow new accounts Nobody can create a new account on this server."))

            val ownerOnly = CompletableDeferred<Pair<HttpStatusCode, String>>()
            patchGate = ownerOnly
            ui.click("Allow new accounts")
            assertEquals(ToggleableState.On, ui.toggleState("Allow new accounts"))
            ownerOnly.complete(HttpStatusCode.Forbidden to """{"error":"owner","error_code":"owner_required"}""")
            ui.await("reverted with owner copy") { ui.has(allowNewAccountsOwnerOnly) }
            assertEquals(ToggleableState.Off, ui.toggleState("Allow new accounts"))
        } finally { scene.close(); scope.cancel(); remote.close() }
    }

    @Test fun memberDoesNotSeeAllowNewAccountsOrFetchAdminSettings() {
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val paths = EngineRequests<String>()
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val remote = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
            paths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/api/auth/me" -> respond(
                    """{"account":{"id":"2","username":"member","name":"Member Name","role":"member"},"role":"member","capabilities":{"manage_account":false,"manage_own_account":true}}""",
                    HttpStatusCode.OK, json)
                else -> respond("{}", HttpStatusCode.NotFound, json)
            }
        }) { configureTransport() }, browserMode = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1",
                profiles = listOf(Profile("1", "Member", null)), settingsPage = SettingsPage(accountSection))
        }
        val scene = ImageComposeScene(390, 1400, Density(1f)) {
            val state by controller.state.collectAsState()
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                SettingsRoute(state, controller, browser = false, television = false, compact = true)
            } }
        }
        try {
            val ui = Ui(scene)
            ui.await("member identity loaded") { ui.has("Role Member") }
            assertFalse(ui.hasPrefix("Allow new accounts"))
            assertFalse(ui.has("SERVER"))
            assertTrue(paths.none { it == "/api/auth/admin/settings" }, "member must not fetch admin settings: $paths")
        } finally { scene.close(); scope.cancel(); remote.close() }
    }

    @Test fun olderServer404HidesAllowNewAccountsWithoutBreakingAccountSecurity() {
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val paths = EngineRequests<String>()
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val remote = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
            paths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/api/auth/me" -> respond(
                    """{"account":{"id":"1","username":"viewer","name":"Viewer Name","role":"owner"},"role":"owner","capabilities":{"manage_account":true,"manage_own_account":true}}""",
                    HttpStatusCode.OK, json)
                else -> respond("{}", HttpStatusCode.NotFound, json)
            }
        }) { configureTransport() }, browserMode = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1",
                profiles = listOf(Profile("1", "Viewer", null)), settingsPage = SettingsPage(accountSection))
        }
        val scene = ImageComposeScene(1280, 1400, Density(1f)) {
            val state by controller.state.collectAsState()
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                SettingsRoute(state, controller, browser = false, television = false, desktop = true)
            } }
        }
        try {
            val ui = Ui(scene)
            ui.await("owner identity loaded") { ui.has("Role Owner") && paths.any { it == "/api/auth/admin/settings" } }
            assertFalse(ui.hasPrefix("Allow new accounts"))
            assertFalse(ui.has("SERVER"))
            assertFalse(ui.has("Retry account"))
            assertNull(controller.state.value.error)
        } finally { scene.close(); scope.cancel(); remote.close() }
    }

    private fun ui(fake: Fake, width: Int = 390, keys: PasskeyAccount? = null, shown: State<Boolean> = mutableStateOf(true), block: (Ui) -> Unit) {
        val confirmations = AccountConfirmations()
        val model = keys?.let { PasskeySettingsModel(it, Browser(), CoroutineScope(Dispatchers.Unconfined + Job()), confirmations) }
        val scene = ImageComposeScene(width, 1400, Density(1f)) {
            var identity by remember { mutableStateOf(fake.identity) }
            LaunchedEffect(fake.savedIdentity) { identity = fake.identity }
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                if (shown.value) AccountSecurityScreen(identity, false, null, {}, fake.actions, compact = width < 640, passkeys = model, confirmations = confirmations)
            } }
        }
        try { val ui = Ui(scene); ui.frames(); block(ui) } finally { scene.close() }
    }

    private class Ui(val scene: ImageComposeScene) {
        private var frame = 0L
        fun frames(count: Int = 16) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun texts() = nodes().map(::text).filter { it.isNotEmpty() }
        fun has(value: String) = nodes().any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == value } } ||
            value in texts()
        fun hasPrefix(value: String) = texts().any { it.startsWith(value) }
        private fun labelled(node: SemanticsNode, value: String) =
            node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == value
        fun clickable(value: String) = nodes().any { labelled(it, value) && it.config.contains(SemanticsActions.OnClick) }
        fun toggleState(value: String): ToggleableState? =
            nodes().lastOrNull { labelled(it, value) }?.config?.getOrNull(SemanticsProperties.ToggleableState)
        fun disabled(value: String) = nodes().any { labelled(it, value) && it.config.contains(SemanticsProperties.Disabled) }
        fun click(value: String) {
            frame = scene.clickWhenReady(what = "a clickable '$value'", from = frame) {
                nodes().lastOrNull { labelled(it, value) && it.config.contains(SemanticsActions.OnClick) }
            }
            frames()
        }
        private fun field(label: String) = assertNotNull(nodes().lastOrNull { node ->
            node.config.contains(SemanticsActions.SetText) && text(node).startsWith(label)
        }, "No field \"$label\": ${texts()}")
        fun hasField(label: String) = nodes().any { it.config.contains(SemanticsActions.SetText) && text(it).startsWith(label) }
        fun fieldValue(label: String) = field(label).config.getOrNull(SemanticsProperties.EditableText)?.text
        fun type(label: String, value: String) {
            assertTrue(field(label).config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)), "cannot type into $label")
            frames()
        }
        fun await(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(from = frame, what = what, condition = condition)
            frames()
        }
    }
}
