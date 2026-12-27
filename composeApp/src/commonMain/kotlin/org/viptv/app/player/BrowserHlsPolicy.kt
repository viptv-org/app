package org.viptv.app.player

internal enum class BrowserHlsEngine { Mse, Native }

internal fun browserHlsEngine(mseSupported: Boolean, nativeHlsSupported: Boolean, chromium: Boolean): BrowserHlsEngine =
    if (nativeHlsSupported && !chromium) BrowserHlsEngine.Native
    else if (mseSupported) BrowserHlsEngine.Mse
    else BrowserHlsEngine.Native

internal fun isChromiumBrowser(userAgent: String): Boolean =
    listOf("Chrome/", "CriOS/", "Chromium/").any { it in userAgent }
