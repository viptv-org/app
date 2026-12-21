package org.viptv.app

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.WString
import java.awt.GraphicsEnvironment
import java.awt.Toolkit

internal const val DESKTOP_APP_ID = "org.viptv.app"

private interface Shell32AppUserModelId : Library {
    fun SetCurrentProcessExplicitAppUserModelID(appId: WString): Int
}

private object Shell32AppUserModelIdLibrary {
    val api: Shell32AppUserModelId by lazy { Native.load("shell32", Shell32AppUserModelId::class.java) }
}

internal fun configureDesktopApplicationIdentity() {
    val os = System.getProperty("os.name").orEmpty()
    when {
        os.startsWith("Windows") -> runCatching {
            Shell32AppUserModelIdLibrary.api.SetCurrentProcessExplicitAppUserModelID(WString(DESKTOP_APP_ID))
        }
        os.startsWith("Linux") && !GraphicsEnvironment.isHeadless() -> runCatching {
            Toolkit.getDefaultToolkit()
            val field = Class.forName("sun.awt.X11.XToolkit").getDeclaredField("awtAppClassName")
            field.isAccessible = true
            field.set(null, DESKTOP_APP_ID)
        }
    }
}
