package org.viptv.app.connection

import kotlinx.browser.window

internal actual fun deviceDisplayName(): String = browserDeviceName(runCatching { window.navigator.userAgent }.getOrDefault(""))
