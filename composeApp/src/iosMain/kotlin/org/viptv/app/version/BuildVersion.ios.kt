package org.viptv.app.version

import platform.Foundation.NSBundle

internal actual fun packagedBuildVersion(): String? =
    (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String)
        ?.trim()?.takeIf(String::isNotEmpty)
