package org.viptv.app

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
}
