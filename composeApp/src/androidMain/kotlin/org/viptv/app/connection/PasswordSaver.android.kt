package org.viptv.app.connection

import androidx.credentials.CreatePasswordRequest
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

internal actual fun platformPasswordSaver(): PasswordSaver = AndroidPasswordSaver({ AndroidCredentials.host })

internal class AndroidPasswordSaver(private val host: () -> CredentialHost?, private val scope: CoroutineScope = MainScope()) : PasswordSaver {
    override fun accepted(typed: TypedPassword, formOpen: Boolean) {
        val owner = host() ?: return
        if (AutofilledPassword.take(typed.password)) return
        val throughAutofill = formOpen && runCatching { owner.savesThroughAutofill() }.getOrDefault(false)
        if (throughAutofill) runCatching { owner.commitAutofill() }
        else scope.launch {
            runCatching { owner.manager.createCredential(owner.activity, CreatePasswordRequest(typed.username, typed.password)) }
        }
    }
}

internal object AutofilledPassword {
    private var digest: ByteArray? = null
    fun remember(password: String) { digest = digest(password) }
    fun take(password: String): Boolean = (digest?.contentEquals(digest(password)) == true).also { digest = null }
    private fun digest(password: String) = MessageDigest.getInstance("SHA-256").digest(password.encodeToByteArray())
}
