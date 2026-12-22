package org.viptv.app.version

import org.viptv.app.updates.desktopBuildVersionName

internal actual fun packagedBuildVersion(): String? = desktopBuildVersionName()
