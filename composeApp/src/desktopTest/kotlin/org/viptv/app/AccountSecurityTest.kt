package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.components.authenticationCodeInput
import org.viptv.app.connection.*
import org.viptv.app.state.*
import kotlin.test.*

class AccountSecurityTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    @Test fun theSecuritySummaryKeepsAbsentFieldsUnknown() {
        val full = accountSecurity(Json.parseToJsonElement(
            """{"password_login":false,"totp_enabled":true,"passkeys":2,"recovery_code_set":true,"recovery_generated_at":1765800000}"""))
        assertEquals(AccountSecurity(false, true, 2, true, 1765800000L), full)
        assertEquals(AccountSecurity(passwordLogin = false),
            accountSecurity(Json.parseToJsonElement("""{"password_login_disabled":true}""")))
        assertEquals(AccountSecurity(), accountSecurity(JsonObject(emptyMap())))
        assertNull(accountSecurity(null))
    }

    @Test fun identityRulesMatchRegistration() {
        assertEquals(DisplayNameProblem.Empty, displayNameProblem("   "))
        assertEquals(DisplayNameProblem.TooLong, displayNameProblem("é".repeat(40) + "a"))
        assertNull(displayNameProblem("  Ana  "))
        assertEquals("ana.b", normalizedUsername("  Ana.B "))
        assertEquals(UsernameProblem.Empty, usernameProblem(" "))
        assertEquals(UsernameProblem.Characters, usernameProblem("ana b"))
        assertEquals(UsernameProblem.Characters, usernameProblem("änna"))
        assertEquals(UsernameProblem.TooLong, usernameProblem("a".repeat(81)))
        assertNull(usernameProblem("Ana_B-1@home"))
    }

    @Test fun theCodeFieldDropsSpacesAndDashesAndRefusesAnythingElse() {
        assertEquals("123456", authenticationCodeInput("", "123 456"))
        assertEquals("123456", authenticationCodeInput("", "12-34-56-78"))
        assertEquals("12", authenticationCodeInput("12", "12a"))
    }

    @Test fun theNewRecoveryCodeStaysUntilItIsTickedThenReturnsWithANotice() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, store)
        try {
            controller.mutable.value = ApplicationState(screen = Screen.Settings, settingsPage = SettingsPage(accountSection),
                accountIdentity = AccountIdentity("1", "viewer", "Viewer", "owner", AccountSecurity(recoveryCodeSet = false)))
            controller.showNewRecoveryCode(recoveryKit(buildJsonObject { put("recovery_code", "abcd-efgh") }, recovered = false))
            assertEquals(newRecoveryCodeSection, controller.state.value.settingsPage?.section)
            assertEquals(true, controller.state.value.accountIdentity?.security?.recoveryCodeSet)
            controller.navigateBack()
            assertEquals(newRecoveryCodeSection, controller.state.value.settingsPage?.section, "Back before the tick stays")
            assertEquals(true, controller.state.value.newRecoveryCode?.warned)
            controller.showSettingsPage(SettingsPage("Add-ons"))
            assertEquals(newRecoveryCodeSection, controller.state.value.settingsPage?.section, "another page cannot take over")
            controller.newRecoveryCodeSaved(true)
            assertEquals(false, controller.state.value.newRecoveryCode?.warned)
            controller.navigateBack()
            assertEquals(accountSection, controller.state.value.settingsPage?.section, "Back after the tick acts as Done")
            assertNull(controller.state.value.newRecoveryCode)
            assertEquals(recoveryCodeReplacedNotice, controller.state.value.notice?.text)
            assertFalse(controller.state.value.toString().contains("abcd-efgh"))
        } finally { scope.cancel() }
    }

    @Test fun aSavedIdentityReachesEveryAccountSurfaceAtOnce() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, store)
        try {
            val security = AccountSecurity(totpEnabled = false)
            val before = AccountIdentity("1", "viewer", "Viewer", "owner", security)
            controller.mutable.value = ApplicationState(screen = Screen.Settings, accountIdentity = before,
                accountDevices = AccountDevices(before.copy(security = null), emptyList(), true))
            controller.accountChanged(before.copy(name = "Ana", security = null), displayNameSavedNotice)
            val state = controller.state.value
            assertEquals("Ana", state.accountIdentity?.name)
            assertEquals(security, state.accountIdentity?.security, "the summary survives a write that does not return it")
            assertEquals("Ana", state.accountDevices?.account?.name)
            assertEquals(displayNameSavedNotice, state.notice?.text)
        } finally { scope.cancel() }
    }

    @Test fun adminSettingsReadsAndUpdatesAndHandles404And403Cleanly() = runBlocking {
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val calls = EngineRequests<Pair<HttpMethod, String?>>()
        var getStatus = HttpStatusCode.OK
        var getBody = """{"registration_enabled":true}"""
        var patchStatus = HttpStatusCode.OK
        var patchBody = """{"registration_enabled":false}"""
        val remote = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
            val body = (request.body as? TextContent)?.text
            calls += request.method to body
            assertEquals("/api/auth/admin/settings", request.url.encodedPath)
            if (request.method == HttpMethod.Get) respond(getBody, getStatus, json)
            else respond(patchBody, patchStatus, json)
        }) { configureTransport() }, browserMode = false)
        try {
            assertEquals(AdminServerSettings(true), remote.adminSettings())
            assertEquals(AdminServerSettings(false), remote.updateAdminSettings(false))
            assertEquals(HttpMethod.Patch to """{"registration_enabled":false}""", calls.last())

            getStatus = HttpStatusCode.NotFound; getBody = "{}"
            assertNull(remote.adminSettings())

            getStatus = HttpStatusCode.Forbidden; getBody = """{"error":"owner","code":"owner_required"}"""
            assertNull(remote.adminSettings())

            patchStatus = HttpStatusCode.Forbidden; patchBody = """{"error":"owner","code":"owner_required"}"""
            val failure = assertFailsWith<RemoteFailure> { remote.updateAdminSettings(true) }
            assertEquals(403, failure.status)
            assertEquals(ownerRequiredCode, failure.code)
        } finally { remote.close() }
    }

    @Test fun ownerToggleFlipsOptimisticallyPersistsAndRevertsOnFailure() = runBlocking<Unit> {
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val calls = EngineRequests<Pair<HttpMethod, String?>>()
        var gate: CompletableDeferred<Pair<HttpStatusCode, String>>? = null
        val remote = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
            calls += request.method to (request.body as? TextContent)?.text
            when {
                request.url.encodedPath == "/api/auth/admin/settings" && request.method == HttpMethod.Get ->
                    respond("""{"registration_enabled":true}""", HttpStatusCode.OK, json)
                request.url.encodedPath == "/api/auth/admin/settings" && request.method == HttpMethod.Patch -> {
                    val (status, body) = requireNotNull(gate).await()
                    respond(body, status, json)
                }
                else -> respond("{}", HttpStatusCode.NotFound, json)
            }
        }) { configureTransport() }, browserMode = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, store).also { it.connection = remote }
        controller.mutable.value = ApplicationState(screen = Screen.Settings, accountRole = "owner", accountOwner = true)
        try {
            controller.refreshAdminServerSettings()
            controller.adminSettingsJob?.join()
            assertEquals(true, controller.state.value.serverRegistrationEnabled)

            val ok = CompletableDeferred<Pair<HttpStatusCode, String>>()
            gate = ok
            controller.setAllowNewAccounts(false)
            assertEquals(false, controller.state.value.serverRegistrationEnabled)
            ok.complete(HttpStatusCode.OK to """{"registration_enabled":false}""")
            controller.mutationJobs[ALLOW_NEW_ACCOUNTS_TARGET]?.join()
            assertEquals(false, controller.state.value.serverRegistrationEnabled)
            assertEquals(false, controller.state.value.registrationEnabled)
            assertNull(controller.state.value.mutations.failure(ALLOW_NEW_ACCOUNTS_TARGET))
            assertEquals(HttpMethod.Patch to """{"registration_enabled":false}""", calls.last())

            val fail = CompletableDeferred<Pair<HttpStatusCode, String>>()
            gate = fail
            controller.setAllowNewAccounts(true)
            assertEquals(true, controller.state.value.serverRegistrationEnabled)
            fail.complete(HttpStatusCode.InternalServerError to """{"error":"boom"}""")
            controller.mutationJobs[ALLOW_NEW_ACCOUNTS_TARGET]?.join()
            assertEquals(false, controller.state.value.serverRegistrationEnabled)
            assertEquals("$allowNewAccountsFailed Try again.", controller.state.value.mutations.failure(ALLOW_NEW_ACCOUNTS_TARGET))

            val forbidden = CompletableDeferred<Pair<HttpStatusCode, String>>()
            gate = forbidden
            controller.setAllowNewAccounts(true)
            assertEquals(true, controller.state.value.serverRegistrationEnabled)
            forbidden.complete(HttpStatusCode.Forbidden to """{"error":"owner","error_code":"owner_required"}""")
            controller.mutationJobs[ALLOW_NEW_ACCOUNTS_TARGET]?.join()
            assertEquals(false, controller.state.value.serverRegistrationEnabled)
            assertEquals(allowNewAccountsOwnerOnly, controller.state.value.mutations.failure(ALLOW_NEW_ACCOUNTS_TARGET))
        } finally { scope.cancel(); remote.close() }
    }

    @Test fun memberAndLocalModeNeverFetchOrWriteAdminSettings() = runBlocking<Unit> {
        val paths = EngineRequests<String>()
        val remote = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
            paths += request.url.encodedPath
            respond("""{"registration_enabled":true}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }, browserMode = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, store).also { it.connection = remote }
        try {
            controller.mutable.value = ApplicationState(screen = Screen.Settings, accountRole = "member", accountOwner = false)
            controller.refreshAdminServerSettings()
            controller.setAllowNewAccounts(false)
            assertTrue(paths.isEmpty())
            assertNull(controller.state.value.serverRegistrationEnabled)

            controller.mutable.value = ApplicationState(screen = Screen.Settings, localMode = true, accountRole = "owner", accountOwner = true)
            controller.refreshAdminServerSettings()
            controller.setAllowNewAccounts(false)
            assertTrue(paths.isEmpty())
        } finally { scope.cancel(); remote.close() }
    }

    @Test fun olderServer404LeavesAdminSettingsHiddenWithoutError() = runBlocking<Unit> {
        val paths = EngineRequests<String>()
        val remote = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
            paths += request.url.encodedPath
            respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }, browserMode = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, store).also { it.connection = remote }
        controller.mutable.value = ApplicationState(screen = Screen.Settings, accountRole = "owner", accountOwner = true)
        try {
            controller.refreshAdminServerSettings()
            controller.adminSettingsJob?.join()
            assertEquals(listOf("/api/auth/admin/settings"), paths)
            assertNull(controller.state.value.serverRegistrationEnabled)
            assertNull(controller.state.value.error)
        } finally { scope.cancel(); remote.close() }
    }
}
