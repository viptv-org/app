package org.viptv.app.cast

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.*
import org.viptv.app.connection.ServerIdentity

internal interface CastSender {
    val link: StateFlow<CastLink>
    val events: Flow<CastEvent>
    fun choose()
    suspend fun load(load: CastLoad)
    fun send(message: JsonObject)
    fun play()
    fun pause()
    fun seek(positionMillis: Long)
    fun volume(level: Float)
    fun mute(muted: Boolean)
    fun tracks(active: List<Long>)
    fun unload()
    fun end()
    fun leave()
    fun reconnect()
}

internal object NoCastSender : CastSender {
    override val link: StateFlow<CastLink> = MutableStateFlow(CastLink.None)
    override val events: Flow<CastEvent> = emptyFlow()
    override fun choose() {}
    override suspend fun load(load: CastLoad) {}
    override fun send(message: JsonObject) {}
    override fun play() {}
    override fun pause() {}
    override fun seek(positionMillis: Long) {}
    override fun volume(level: Float) {}
    override fun mute(muted: Boolean) {}
    override fun tracks(active: List<Long>) {}
    override fun unload() {}
    override fun end() {}
    override fun leave() {}
    override fun reconnect() {}
}

internal expect fun platformCastSender(appId: String): CastSender

internal fun castMessage(text: String): CastEvent? {
    val message = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
    fun field(name: String) = message[name]?.jsonPrimitive?.contentOrNull
    return when (field("type")) {
        "facts" -> (message["facts"] as? JsonObject)?.let { CastEvent.Facts(it) }
        "state" -> when (val state = field("state")) {
            "playing", "opening" -> field("profile_id")?.let { profile ->
                CastEvent.PlayingFor(field("playback_id"), profile, field("profile_name") ?: "another profile", field("title").orEmpty(),
                    playing = state == "playing", server = (message["server"] as? JsonObject)?.let(::castServer))
            } ?: CastEvent.FirstFrame(field("playback_id")).takeIf { state == "playing" }
            "failed" -> CastEvent.LoadFailed(field("playback_id"))
            else -> null
        }
        "lease_lost" -> CastEvent.LeaseLost(field("playback_id"), field("error_code"))
        else -> null
    }
}

private fun castServer(server: JsonObject): ServerIdentity? {
    fun field(name: String) = (server[name] as? JsonPrimitive)?.contentOrNull
    return field("address")?.let { ServerIdentity(it, field("id")) }
}

internal fun castHello(device: String): JsonObject = buildJsonObject { put("type", "hello"); put("device", device) }

internal fun castRelease(playbackId: String): JsonObject = buildJsonObject { put("type", "release"); put("playback_id", playbackId) }
