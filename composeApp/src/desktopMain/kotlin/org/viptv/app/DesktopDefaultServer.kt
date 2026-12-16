package org.viptv.app

import java.net.URI

internal fun desktopDefaultServer(raw: String? = System.getenv("VIPTV_DEFAULT_SERVER")): String {
    val trimmed = raw?.trim()?.trimEnd('/').orEmpty()
    if (trimmed.isEmpty()) return ""
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return ""
    if (!uri.scheme.equals("https", ignoreCase = true)) return ""
    if (uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return ""
    if (!uri.rawPath.isNullOrEmpty()) return ""
    if (uri.port != -1 && uri.port !in 1..65535) return ""
    val port = if (uri.port != -1) ":${uri.port}" else ""
    return "https://${uri.host.lowercase()}$port"
}
