package org.viptv.app.version

import kotlinx.browser.document

internal actual fun packagedBuildVersion(): String? =
    document.querySelector("meta[name=viptv-version]")?.getAttribute("content")?.trim()?.takeIf(String::isNotEmpty)