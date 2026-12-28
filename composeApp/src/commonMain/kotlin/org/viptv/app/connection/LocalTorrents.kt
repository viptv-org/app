package org.viptv.app.connection

import kotlinx.serialization.json.JsonObject

internal expect fun localTorrents(): LocalTorrents?

internal const val NATIVE_TORRENT_FAILURE = "native_torrent"
internal const val NATIVE_TORRENT_UNAVAILABLE = "This torrent could not be played on this device."

internal class NativeTorrentFailure(status: Int = 502, message: String = NATIVE_TORRENT_UNAVAILABLE, code: String = NATIVE_TORRENT_FAILURE,
    body: String? = null, detail: String? = null, val admitted: Boolean = true) : RemoteFailure(status, message, code, body, detail = detail)

internal interface LocalTorrents {
    val capability: JsonObject

    suspend fun negotiate(remote: RemoteConnection): Boolean

    suspend fun acquire(remote: RemoteConnection, id: String, request: JsonObject, stage: (String) -> Unit = {}): LocalTorrentPlayback
}

internal interface LocalTorrentPlayback {
    val mediaUrl: String
    val positionSeconds: Double
    suspend fun renew(stats: JsonObject? = null)
    suspend fun firstFrame()
    suspend fun close()
}
