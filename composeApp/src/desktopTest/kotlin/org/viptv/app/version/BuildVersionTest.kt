package org.viptv.app.version

import org.viptv.app.connection.ClientPlatform
import org.viptv.app.connection.ViptvClientIdentity
import org.viptv.app.connection.clientIdentity
import org.viptv.app.updates.DesktopBuild
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BuildVersionTest {
    private fun withLauncherVersion(version: String?, body: () -> Unit) {
        val properties = listOf("viptv.version.name", "viptv.version.code")
        val previous = properties.associateWith(System::getProperty)
        try {
            properties.forEach(System::clearProperty)
            if (version != null) {
                System.setProperty("viptv.version.name", version)
                System.setProperty("viptv.version.code", "3589")
            }
            body()
        } finally {
            properties.forEach { property ->
                previous[property]?.let { System.setProperty(property, it) } ?: System.clearProperty(property)
            }
        }
    }

    @Test fun aBuildReportsTheVersionItsLauncherWasStartedWith() = withLauncherVersion("0.1.2589+b006f28") {
        assertEquals("0.1.2589+b006f28", BuildVersion.name)
        assertEquals("0.1.2589+b006f28", BuildVersion.displayName)
        assertEquals("desktop-windows/0.1.2589+b006f28", clientIdentity(ClientPlatform.DesktopWindows, BuildVersion.name))
        assertEquals("0.1.2589+b006f28", DesktopBuild.current()?.versionName)
    }

    @Test fun theClientIdentityCarriesTheBuildVersion() = withLauncherVersion("0.1.2589+b006f28") {
        assertEquals(BuildVersion.name, ViptvClientIdentity.value.substringAfter('/'))
    }

    @Test fun aRunWithoutVersionPropertiesStillStarts() = withLauncherVersion(null) {
        assertNull(DesktopBuild.current())
        assertEquals(UNKNOWN_BUILD_VERSION, BuildVersion.name)
        assertEquals("Development build", BuildVersion.displayName)
        assertEquals("Development build", BuildVersion.display(UNKNOWN_BUILD_VERSION))
        assertEquals("desktop-linux/$UNKNOWN_BUILD_VERSION", clientIdentity(ClientPlatform.DesktopLinux, BuildVersion.name))
    }
}
