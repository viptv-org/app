package org.viptv.app.connection

internal const val TMDB_KEY_REJECTED = "tmdb_key_rejected"
internal const val TMDB_UNAVAILABLE = "tmdb_unavailable"
internal const val VSOURCES_UNAVAILABLE = "vsources_unavailable"

private val sourceIntegrationCodes = setOf(TMDB_KEY_REJECTED, TMDB_UNAVAILABLE, VSOURCES_UNAVAILABLE)

internal expect fun canonicalApiErrorMessage(status: Int, error: String?, code: String?): String?

internal fun sourceIntegrationErrorText(code: String?, error: String?): String? {
    if (code !in sourceIntegrationCodes) return null
    return canonicalApiErrorMessage(0, null, code) ?: error?.trim()?.takeIf { it.isNotEmpty() }
}
