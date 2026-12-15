package org.viptv.app.connection

import java.util.prefs.Preferences

private object DesktopInstallationIdStore : InstallationIdStore {
    private val node by lazy { Preferences.userRoot().node("org/viptv/app/installation") }
    override fun read(): String? = node.get("client-device-id-v1", null)
    override fun write(value: String) {
        node.put("client-device-id-v1", value)
        node.flush()
    }
}

internal actual fun installationIdStore(): InstallationIdStore = DesktopInstallationIdStore
