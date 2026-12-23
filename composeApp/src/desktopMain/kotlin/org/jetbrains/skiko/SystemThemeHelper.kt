package org.jetbrains.skiko

// Skiko's helper reads the desktop portal over D-Bus; Compose calls it before the first frame, and VIPTV uses its own theme.
class SystemThemeHelper private constructor() {
    fun getCurrentSystemTheme(): Int = 1

    companion object {
        @JvmField
        val INSTANCE = SystemThemeHelper()
    }
}
