package org.viptv.app.smartcast

interface SmartCastCredentialStore {
    fun loadToken(tvOrigin: String): String?
    fun loadCertificatePin(tvOrigin: String): String?
    fun saveToken(tvOrigin: String, token: String)
    fun saveCertificatePin(tvOrigin: String, pin: String)
    fun clear(tvOrigin: String)
}
