package org.viptv.app

import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.viptv.app.connection.*
import org.viptv.app.features.settings.AccountConfirmation
import org.viptv.app.features.settings.AccountConfirmations
import org.viptv.app.features.settings.PasskeyCopy
import org.viptv.app.features.settings.PasskeySettingsModel
import org.viptv.app.features.settings.passkeyStepUpElsewhere
import kotlin.test.*

class PasskeySettingsModelTest {
    private class FakeAuthenticator(override val available: Boolean = true) : PasskeyAuthenticator {
        var failure: Exception? = null
        override suspend fun create(publicKey: JsonObject): JsonObject = failure?.let { throw it } ?: buildJsonObject {}
        override suspend fun get(publicKey: JsonObject, conditional: Boolean): JsonObject = failure?.let { throw it } ?: buildJsonObject {}
        override fun suggestedName() = "Chrome on macOS"
    }

    private class FakeAccount(var current: PasskeySecurity?) : PasskeyAccount {
        val calls = mutableListOf<String>()
        var stepUpMethod: String? = null
        var failNext: Exception? = null
        private fun requireStepUp(passkeyOnly: Boolean = false) {
            if (stepUpMethod == null || (passkeyOnly && stepUpMethod != "passkey"))
                throw RemoteFailure(403, "Confirm it's you to continue.", stepUpRequiredCode)
        }
        private fun failIfSet() { failNext?.let { failNext = null; throw it } }
        override suspend fun security() = current
        override suspend fun stepUpWithPasskey(authenticator: PasskeyAuthenticator) {
            calls += "step-up:passkey"; authenticator.get(buildJsonObject {}); stepUpMethod = "passkey"
        }
        override suspend fun register(authenticator: PasskeyAuthenticator, name: String): AccountPasskey {
            calls += "register"; requireStepUp(); failIfSet(); authenticator.create(buildJsonObject {})
            return AccountPasskey("new", name, created_at = 200)
        }
        override suspend fun rename(id: String, name: String): AccountPasskey {
            calls += "rename:$id"; failIfSet()
            return current!!.passkeys.first { it.id == id }.copy(name = name)
        }
        override suspend fun remove(id: String) {
            calls += "remove:$id"; requireStepUp(); failIfSet()
        }
        override suspend fun setPasswordLogin(enabled: Boolean, password: String?) {
            calls += "password-login:$enabled"; requireStepUp(passkeyOnly = true); failIfSet()
        }
    }

    private val laptop = AccountPasskey("a", "Laptop", created_at = 100, last_used_at = 150)
    private val phone = AccountPasskey("b", "Phone", backed_up = true, created_at = 120)
    private fun security(passkeys: List<AccountPasskey> = listOf(phone, laptop), passwordLogin: Boolean = true, recovery: Boolean = true) =
        PasskeySecurity(passkeys, passwordLogin, recovery)

    private val confirmations = AccountConfirmations()
    private val announced = mutableListOf<String>()

    private fun model(account: FakeAccount, authenticator: PasskeyAuthenticator = FakeAuthenticator()) =
        PasskeySettingsModel(account, authenticator, CoroutineScope(Dispatchers.Unconfined + Job()), confirmations, announced::add)
            .also { it.load() }

    private fun stepUp(account: FakeAccount, method: String) {
        account.calls += "step-up:$method"; account.stepUpMethod = method
        confirmations.finish(true)
    }

    @Test fun listsPasskeysAndRenamesWithoutStepUp() {
        val account = FakeAccount(security())
        val model = model(account)
        assertEquals(listOf("b", "a"), model.security!!.passkeys.map { it.id })
        model.openRename(laptop)
        model.rename(laptop, "  Work laptop ")
        assertEquals("Work laptop", model.security!!.passkeys.first { it.id == "a" }.name)
        assertNull(model.renaming)
        assertEquals(listOf("rename:a"), account.calls)
    }

    @Test fun renameRejectsInvalidNamesAndKeepsDialogOnFailure() {
        val account = FakeAccount(security())
        val model = model(account)
        assertEquals("Enter a name.", validPasskeyName("   "))
        assertEquals("Use at most 64 characters.", validPasskeyName("x".repeat(65)))
        model.openRename(laptop)
        model.rename(laptop, "")
        assertTrue(account.calls.isEmpty())
        account.failNext = RemoteFailure(500, "boom")
        model.rename(laptop, "Desk")
        assertEquals(laptop, model.renaming)
        assertEquals(PasskeyCopy.renameFailed, model.dialogError)
    }

    @Test fun removeAsksForStepUpThenRetriesOnce() {
        val account = FakeAccount(security())
        val model = model(account)
        model.openRemove(laptop)
        model.remove(laptop)
        assertEquals(AccountConfirmation.StepUp(passkeyOnly = false), confirmations.showing)
        assertEquals("remove:a", model.pending)
        stepUp(account, "password")
        assertNull(confirmations.showing)
        assertEquals(listOf("remove:a", "step-up:password", "remove:a"), account.calls)
        assertEquals(listOf("b"), model.security!!.passkeys.map { it.id })
        assertEquals(PasskeyCopy.removed, model.notice)
        assertEquals(listOf(PasskeyCopy.removed), announced)
        assertNull(model.pending)
    }

    @Test fun cancellingTheStepUpSendsNothingAndShowsNothing() {
        val account = FakeAccount(security())
        val model = model(account)
        model.remove(laptop)
        confirmations.finish(false)
        assertNull(confirmations.showing); assertNull(model.pending)
        assertNull(model.dialogError); assertNull(model.error)
        assertEquals(listOf("remove:a"), account.calls)
    }

    @Test fun lastPasskeyCannotBeRemovedWhilePasskeyOnly() {
        val account = FakeAccount(security(listOf(laptop), passwordLogin = false))
        val model = model(account)
        assertEquals(PasskeyCopy.lastPasskey, model.removeBlockedReason(laptop))
        model.openRemove(laptop)
        assertNull(model.removing)
        val serverGuard = FakeAccount(security(listOf(laptop, phone), passwordLogin = false)).apply {
            stepUpMethod = "passkey"; failNext = RemoteFailure(409, "conflict", lastPasskeyRequiredCode)
        }
        val raced = model(serverGuard)
        raced.openRemove(laptop)
        raced.remove(laptop)
        assertEquals(PasskeyCopy.lastPasskey, raced.dialogError)
        assertEquals(2, raced.security!!.passkeys.size)
    }

    @Test fun passkeyOnlySwitchNeedsAPasskeyAndARecoveryCode() {
        assertEquals(PasskeyCopy.addPasskeyFirst, model(FakeAccount(security(emptyList()))).switchBlockedReason())
        assertEquals(PasskeyCopy.makeRecoveryFirst, model(FakeAccount(security(recovery = false))).switchBlockedReason())
        assertEquals(passkeyStepUpElsewhere, model(FakeAccount(security()), FakeAuthenticator(available = false)).switchBlockedReason())
        assertNull(model(FakeAccount(security())).switchBlockedReason())
    }

    @Test fun turningOnPasskeyOnlyRequiresAPasskeyStepUp() {
        val account = FakeAccount(security()).apply { stepUpMethod = "password" }
        val model = model(account)
        model.requestSwitch()
        assertTrue(model.turningOn)
        model.turnOnPasskeyOnly()
        assertEquals(AccountConfirmation.StepUp(passkeyOnly = true), confirmations.showing)
        stepUp(account, "passkey")
        assertTrue(model.passkeyOnly)
        assertFalse(model.turningOn)
        assertEquals(PasskeyCopy.onlyOn, model.notice)
        assertEquals(listOf("password-login:false", "step-up:passkey", "password-login:false"), account.calls)
    }

    @Test fun makingANewRecoveryCodeLeavesTheTurnOnDialogAndReturnsToIt() {
        val account = FakeAccount(security(recovery = false))
        val model = model(account)
        assertFalse(model.leaveTurnOnForRecovery(), "nothing to leave while the dialog is closed")
        model.returnFromRecovery()
        assertFalse(model.turningOn, "a return without a leave opens nothing")
        account.current = security()
        model.load()
        model.requestSwitch()
        assertTrue(model.leaveTurnOnForRecovery())
        assertFalse(model.turningOn)
        model.returnFromRecovery()
        assertTrue(model.turningOn, "a cancelled recovery flow comes back to the dialog")
        model.closeSwitch()
        account.current = security(recovery = false)
        model.load()
        model.requestSwitch()
        assertFalse(model.turningOn, "the switch is blocked without a recovery code")
        account.current = security()
        model.load()
        model.requestSwitch()
        assertTrue(model.leaveTurnOnForRecovery())
        model.returnFromRecovery(made = true)
        assertTrue(model.turningOn)
        assertTrue(model.security!!.recoveryCodeSet)
        model.returnFromRecovery(made = true)
        assertEquals(emptyList(), account.calls, "the link itself writes nothing")
    }

    @Test fun turningPasswordSignInBackOnNeedsANewPassword() {
        val account = FakeAccount(security(passwordLogin = false)).apply { stepUpMethod = "passkey" }
        val model = model(account)
        model.requestSwitch()
        assertTrue(model.turningOff)
        model.turnOnPassword("short")
        assertTrue(account.calls.isEmpty())
        model.turnOnPassword("a long enough password")
        assertFalse(model.passkeyOnly)
        assertEquals(PasskeyCopy.passwordOn, model.notice)
    }

    @Test fun addingAPasskeyNamesItAndCancellationShowsNothing() {
        val authenticator = FakeAuthenticator()
        val account = FakeAccount(security()).apply { stepUpMethod = "password" }
        val model = model(account, authenticator)
        authenticator.failure = PasskeyCancelled()
        model.add()
        assertNull(model.error); assertNull(model.pending); assertNull(model.naming)
        authenticator.failure = PasskeyAlreadyOnDevice()
        model.add()
        assertEquals(PasskeyCopy.alreadyOnDevice, model.error)
        authenticator.failure = null
        model.add()
        assertEquals("Chrome on macOS", model.naming?.name)
        assertEquals("new", model.security!!.passkeys.first().id)
        assertEquals(PasskeyCopy.added, model.notice)
        model.closeNaming()
        assertNull(model.naming)
    }

    @Test fun platformsWithoutWebAuthnCannotAddAndPasskeyOnlyRemovalSaysUseTheWeb() {
        val model = model(FakeAccount(security(passwordLogin = false)), FakeAuthenticator(available = false))
        assertFalse(model.canCreate)
        model.add()
        assertNull(model.pending)
        assertEquals(passkeyStepUpElsewhere, model.removeBlockedReason(laptop))
    }

    @Test fun serverWithoutPasskeyRoutesIsUnsupported() {
        val model = model(FakeAccount(null))
        assertTrue(model.unsupported)
        assertNull(model.security)
    }

    @Test fun route404OnMutationsUsesTheUnsupportedCopyWithoutHidingNotFound() {
        val account = FakeAccount(security()).apply { stepUpMethod = "passkey" }
        val model = model(account)

        account.failNext = RemoteFailure(404, "Not found")
        model.add()
        assertEquals(passkeyUnsupportedMessage, model.error)

        account.failNext = RemoteFailure(404, "Not found")
        model.openRename(laptop)
        model.rename(laptop, "Desk")
        assertEquals(passkeyUnsupportedMessage, model.dialogError)

        account.failNext = RemoteFailure(404, "Not found", passkeyNotFoundCode)
        model.rename(laptop, "Desk")
        assertEquals(PasskeyCopy.renameFailed, model.dialogError)
        model.closeNaming()

        account.failNext = RemoteFailure(404, "Not found")
        model.openRemove(laptop)
        model.remove(laptop)
        assertEquals(passkeyUnsupportedMessage, model.dialogError)

        account.failNext = RemoteFailure(404, "Not found", passkeyNotFoundCode)
        model.remove(laptop)
        assertEquals(PasskeyCopy.removeFailed, model.dialogError)
        model.closeRemove()

        account.failNext = RemoteFailure(404, "Not found")
        model.requestSwitch()
        model.turnOnPasskeyOnly()
        assertEquals(passkeyUnsupportedMessage, model.dialogError)
        model.closeSwitch()

        val passkeyOnlyAccount = FakeAccount(security(passwordLogin = false)).apply { stepUpMethod = "passkey" }
        val passkeyOnlyModel = model(passkeyOnlyAccount)
        passkeyOnlyAccount.failNext = RemoteFailure(404, "Not found")
        passkeyOnlyModel.requestSwitch()
        passkeyOnlyModel.turnOnPassword("a long enough password")
        assertEquals(passkeyUnsupportedMessage, passkeyOnlyModel.dialogError)
    }

    @Test fun limitDisablesAdding() {
        val many = (1..20).map { AccountPasskey("k$it", "Key $it", created_at = it.toLong()) }
        val account = FakeAccount(security(many))
        val model = model(account)
        assertTrue(model.atLimit)
        model.add()
        assertTrue(account.calls.isEmpty())
    }
}
