package org.viptv.app.downloads

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

private const val REMOTE_TRACKS_MILLIS = 8_000L
private const val REMOTE_TRACKS_REQUESTS = 12

internal suspend fun remoteTracks(client: HttpClient, url: String, headers: Map<String, String>): List<DownloadTrack>? {
    var requests = 0
    return withTimeoutOrNull(REMOTE_TRACKS_MILLIS) {
        try {
            containerTracks { offset, count ->
                if (++requests > REMOTE_TRACKS_REQUESTS) ByteArray(0) else client.range(url, headers, offset, count)
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
    }
}

private suspend fun HttpClient.range(url: String, headers: Map<String, String>, offset: Long, count: Int): ByteArray = prepareGet(url) {
    headers.forEach { (key, value) -> header(key, value) }
    header(HttpHeaders.Range, "bytes=$offset-${offset + count - 1}")
}.execute { response ->
    if (response.status.value != 206) return@execute ByteArray(0)
    val channel = response.bodyAsChannel()
    val bytes = ByteArray(count)
    var filled = 0
    while (filled < count) {
        val read = channel.readAvailable(bytes, filled, count - filled)
        if (read < 0) break
        filled += read
    }
    bytes.copyOf(filled)
}
