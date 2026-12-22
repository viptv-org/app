package org.viptv.app.version

internal actual fun packagedBuildVersion(): String? =
    System.getProperty("viptv.version.name")?.trim()?.takeIf(String::isNotEmpty)
