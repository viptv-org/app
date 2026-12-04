package org.viptv.app.connection

internal actual fun defaultClientPlatform() = System.getProperty("os.name").orEmpty().let {
    when {
        it.startsWith("Windows") -> ClientPlatform.DesktopWindows
        it.startsWith("Mac") -> ClientPlatform.DesktopMacos
        else -> ClientPlatform.DesktopLinux
    }
}
