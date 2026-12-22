package org.viptv.app

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.WString
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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

internal fun refreshLegacyLinuxDesktopEntry(
    dataHome: String? = System.getenv("XDG_DATA_HOME"),
    userHome: String = System.getProperty("user.home").orEmpty(),
) {
    if (!System.getProperty("os.name").orEmpty().startsWith("Linux")) return
    val data = dataHome?.takeIf { it.isNotBlank() } ?: "$userHome/.local/share"
    val entry = File(data, "applications/viptv-experiment.desktop")
    if (!entry.isFile) return
    val lines = entry.readLines()
    if (lines.none { it.startsWith("Exec=") && it.contains("bin/VIPTV-Experiment") }) return
    val updated = lines.map { line ->
        when {
            line.startsWith("Exec=") -> line.replace("bin/VIPTV-Experiment", "bin/VIPTV")
            line.startsWith("Icon=") -> line.replace("lib/VIPTV-Experiment.png", "lib/VIPTV.png")
            else -> line
        }
    }.toMutableList()
    if (updated.none { it.startsWith("StartupWMClass=") }) {
        val nameIndex = updated.indexOfFirst { it.startsWith("Name=") }
        updated.add((nameIndex.takeIf { it >= 0 } ?: 0) + 1, "StartupWMClass=$DESKTOP_APP_ID")
    }
    val temporary = File(entry.parentFile, "${entry.name}.tmp")
    Files.write(temporary.toPath(), (updated.joinToString("\n") + "\n").toByteArray())
    Files.move(temporary.toPath(), entry.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}
