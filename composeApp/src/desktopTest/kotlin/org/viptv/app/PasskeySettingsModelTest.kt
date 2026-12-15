package org.viptv.app

import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.viptv.app.connection.*
import org.viptv.app.features.settings.PasskeyCopy
import org.viptv.app.features.settings.PasskeySettingsModel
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
        var stepUpUntilUsed = false
        var stepUpMethod: String? = null
        var failNext: Exception? = null
        var passwordWrong = false
        private fun requireStepUp(passkeyOnly: Boolean = false) {
            if (stepUpMethod == null || (passkeyOnly && stepUpMethod != "passkey"))
                throw RemoteFailure(403, "Confirm it's you to continue.", stepUpRequiredCode)
        }
        private fun failIfSet() { failNext?.let { failNext = null; throw it } }
        override suspend fun security() = current
        override suspend fun stepUpWithPassword(password: String) {
            calls += "step-up:password"
            if (passwordWrong) throw RemoteFailure(400, "That password is not correct.", passwordIncorrectCode)
            stepUpMethod = "password"
        }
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

    private fun model(account: FakeAccount, authenticator: PasskeyAuthenticator = FakeAuthenticator()) =
        PasskeySettingsModel(account, authenticator, CoroutineScope(Dispatchers.Unconfined + Job())).also { it.load() }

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
        val request = assertNotNull(model.stepUp)
        assertFalse(request.passkeyOnly)
        model.confirmWithPassword("correct horse")
        assertNull(model.stepUp)
        assertEquals(listOf("remove:a", "step-up:password", "remove:a"), account.calls)
        assertEquals(listOf("b"), model.security!!.passkeys.map { it.id })
        assertEquals(PasskeyCopy.removed, model.notice)
        assertNull(model.pending)
    }

    @Test fun wrongStepUpPasswordKeepsDialogAndSendsNothing() {
        val account = FakeAccount(security()).apply { passwordWrong = true }
        val model = model(account)
        model.remove(laptop)
        model.confirmWithPassword("nope")
        assertNotNull(model.stepUp)
        assertEquals(PasskeyCopy.wrongPassword, model.stepUpError)
        model.cancelStepUp()
        assertNull(model.stepUp); assertNull(model.pending)
        assertEquals(listOf("remove:a", "step-up:password"), account.calls)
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
        assertEquals(PasskeyCopy.confirmOnWeb, model(FakeAccount(security()), FakeAuthenticator(available = false)).switchBlockedReason())
        assertNull(model(FakeAccount(security())).switchBlockedReason())
    }

    @Test fun turningOnPasskeyOnlyRequiresAPasskeyStepUp() {
        val account = FakeAccount(security()).apply { stepUpMethod = "password" }
        val model = model(account)
        model.requestSwitch()
        assertTrue(model.turningOn)
        model.turnOnPasskeyOnly()
        assertTrue(assertNotNull(model.stepUp).passkeyOnly)
        model.confirmWithPasskey()
        assertTrue(model.passkeyOnly)
        assertFalse(model.turningOn)
        assertEquals(PasskeyCopy.onlyOn, model.notice)
        assertEquals(listOf("password-login:false", "step-up:passkey", "password-login:false"), account.calls)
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

    @Test fun passkeyStepUpFailureKeepsDialogWithMessage() {
        val authenticator = FakeAuthenticator()
        val account = FakeAccount(security())
        val model = model(account, authenticator)
        model.remove(laptop)
        authenticator.failure = PasskeyCancelled()
        model.confirmWithPasskey()
        assertNotNull(model.stepUp); assertNull(model.stepUpError)
        authenticator.failure = PasskeyFailed()
        model.confirmWithPasskey()
        assertEquals(PasskeyCopy.passkeyDidNotWork, model.stepUpError)
    }

    @Test fun platformsWithoutWebAuthnCannotAddAndPasskeyOnlyRemovalSaysUseTheWeb() {
        val model = model(FakeAccount(security(passwordLogin = false)), FakeAuthenticator(available = false))
        assertFalse(model.canCreate)
        model.add()
        assertNull(model.pending)
        assertEquals(PasskeyCopy.confirmOnWeb, model.removeBlockedReason(laptop))
    }

    @Test fun serverWithoutPasskeyRoutesIsUnsupported() {
        val model = model(FakeAccount(null))
        assertTrue(model.unsupported)
        assertNull(model.security)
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
