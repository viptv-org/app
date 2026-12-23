package org.viptv.app.connection

import kotlinx.browser.window

private object BrowserInstallationIdStore : InstallationIdStore {
    override fun read(): String? = window.localStorage.getItem("viptv.installation.client-device-id.v1")
    override fun write(value: String) { window.localStorage.setItem("viptv.installation.client-device-id.v1", value) }
}

internal actual fun installationIdStore(): InstallationIdStore = BrowserInstallationIdStore
