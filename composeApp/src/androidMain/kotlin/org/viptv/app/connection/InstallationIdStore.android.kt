package org.viptv.app.connection

import android.content.Context

private object AndroidInstallationIdStore : InstallationIdStore {
    private val preferences get() = AndroidSecrets.context.getSharedPreferences("installation", Context.MODE_PRIVATE)
    override fun read(): String? = preferences.getString("client-device-id-v1", null)
    override fun write(value: String) { preferences.edit().putString("client-device-id-v1", value).commit() }
}

internal actual fun installationIdStore(): InstallationIdStore = AndroidInstallationIdStore
