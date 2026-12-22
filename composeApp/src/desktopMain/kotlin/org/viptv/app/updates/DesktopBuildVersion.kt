package org.viptv.app.updates

internal fun desktopBuildVersionName(): String? =
    System.getProperty("viptv.version.name")?.trim()?.takeIf(String::isNotEmpty)
