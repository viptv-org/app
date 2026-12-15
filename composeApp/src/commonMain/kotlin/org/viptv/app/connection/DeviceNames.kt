package org.viptv.app.connection

internal fun browserDeviceName(userAgent: String): String {
    val browser = when {
        "SamsungBrowser/" in userAgent -> "Samsung Internet"
        "Edg/" in userAgent || "EdgA/" in userAgent || "EdgiOS/" in userAgent -> "Edge"
        "OPR/" in userAgent || "Opera" in userAgent -> "Opera"
        "Firefox/" in userAgent || "FxiOS/" in userAgent -> "Firefox"
        "Chrome/" in userAgent || "CriOS/" in userAgent || "Chromium/" in userAgent -> "Chrome"
        "Safari/" in userAgent && "Version/" in userAgent -> "Safari"
        else -> null
    }
    val system = when {
        "iPhone" in userAgent || "iPod" in userAgent -> "iPhone"
        "iPad" in userAgent -> "iPad"
        "CrOS" in userAgent -> "ChromeOS"
        "Android" in userAgent -> "Android"
        "Windows" in userAgent -> "Windows"
        "Macintosh" in userAgent || "Mac OS X" in userAgent -> "macOS"
        "Linux" in userAgent || "X11" in userAgent -> "Linux"
        else -> null
    }
    return when {
        system == null -> browser ?: "Web browser"
        else -> "${browser ?: "Browser"} on $system"
    }
}

internal fun androidDeviceName(television: Boolean, manufacturer: String, model: String): String {
    val clean = model.filterNot(Char::isISOControl).trim().take(80)
    return when {
        television && manufacturer.equals("Amazon", ignoreCase = true) -> "Fire TV"
        clean.isNotEmpty() -> clean
        television -> "Android TV"
        else -> "Android phone"
    }
}
