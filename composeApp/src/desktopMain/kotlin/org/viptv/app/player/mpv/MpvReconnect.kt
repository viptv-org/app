package org.viptv.app.player.mpv

internal const val MPV_RECONNECT_READING = "reconnect_delay_max=15"

// 503 and 509 stay out: hosts send them to a second connection, and every seek opens one while the first still reads.
private val PassingErrors = listOf(500, 502, 504, 520, 521, 522, 523, 524)

internal fun mpvReconnectOptions(playlist: Boolean): String {
    val errors = if (playlist) "5xx" else PassingErrors.joinToString(",")
    return listOfNotNull(MPV_RECONNECT_READING, "reconnect_on_http_error=%${errors.length}%$errors",
        "reconnect_on_network_error=1".takeIf { playlist }).joinToString(",")
}

private val RefusedOpening = Regex("HTTP error 5\\d\\d|Will (reconnect|retry) at 0 in ")

internal fun mpvRetriesOpening(log: String): Boolean = RefusedOpening.containsMatchIn(log)
