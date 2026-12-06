package org.viptv.app.cast

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.JsonObject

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
