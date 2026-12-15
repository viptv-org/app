package org.viptv.app.connection

import platform.Foundation.NSUserDefaults

private object IosInstallationIdStore : InstallationIdStore {
    override fun read(): String? = NSUserDefaults.standardUserDefaults.stringForKey("viptv.installation.client-device-id.v1")
    override fun write(value: String) { NSUserDefaults.standardUserDefaults.setObject(value, "viptv.installation.client-device-id.v1") }
}

internal actual fun installationIdStore(): InstallationIdStore = IosInstallationIdStore
