package org.viptv.app.smartcast

import java.security.MessageDigest
import org.viptv.app.connection.platformSecrets
import uniffi.viptv_core.SecretStore

internal class DesktopSmartCastTokenStore(
    vaultFactory: () -> SecretStore = ::platformSecrets,
) : SmartCastCredentialStore {
    private val vault by lazy(vaultFactory)

    override fun loadToken(tvOrigin: String): String? = runCatching { vault.get(tokenEntry(tvOrigin)) }.getOrNull()

    override fun loadCertificatePin(tvOrigin: String): String? = runCatching { vault.get(pinEntry(tvOrigin)) }.getOrNull()

    override fun saveToken(tvOrigin: String, token: String) {
        require(token.isNotEmpty() && token.length <= 1024 && token.none { it.isISOControl() })
        vault.put(tokenEntry(tvOrigin), token)
    }

    override fun saveCertificatePin(tvOrigin: String, pin: String) {
        require(pin.length == 64 && pin.all { it.isDigit() || it in 'a'..'f' })
        vault.put(pinEntry(tvOrigin), pin)
    }

    override fun clear(tvOrigin: String) {
        runCatching { vault.remove(tokenEntry(tvOrigin)) }
        runCatching { vault.remove(pinEntry(tvOrigin)) }
    }

    private fun entry(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun tokenEntry(tvOrigin: String) = "smartcast.token.${entry(tvOrigin)}"

    private fun pinEntry(tvOrigin: String) = "smartcast.pin.${entry(tvOrigin)}"
}
