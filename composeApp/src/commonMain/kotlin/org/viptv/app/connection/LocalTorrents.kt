package org.viptv.app.connection

import kotlinx.serialization.json.JsonObject

internal expect fun localTorrents(): LocalTorrents?

internal const val NATIVE_TORRENT_FAILURE = "native_torrent"
internal const val NATIVE_TORRENT_UNAVAILABLE = "This torrent could not be played on this device."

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
