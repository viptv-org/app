package org.viptv.app

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveQuery
import uniffi.viptv_core.LocalEngine
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

internal fun LocalEngine.clearSeededAddons(): LocalEngine = apply {
    Json.parseToJsonElement(addons()).jsonArray.forEach {
        removeAddon(it.jsonObject.getValue("id").jsonPrimitive.content)
    }
}

internal fun NativeLocalConnection.clearSeededAddons(): NativeLocalConnection = apply {
    engine.clearSeededAddons()
}

internal class LocalSetupFixture {
    val directory = Files.createTempDirectory("viptv-local-entry-")
    val path = directory.resolve("local.sqlite").toString()
    val secrets = object : SecretStore {
        private val values = ConcurrentHashMap<String, String>()
        override fun get(key: String) = values[key]
        override fun put(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }
    val native = NativeLocalConnection(path, secrets).clearSeededAddons()
    var liveReads = 0
    @Volatile var closed = false
    val local = object : LocalConnection by native {
        override suspend fun liveChannels(profile: String, query: LiveQuery): LivePage {
            liveReads++
            return LivePage(channels = emptyList(), groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.AVAILABLE)
        }
        override fun close() { if (!closed) { closed = true; native.close() } }
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    fun controller(scope: CoroutineScope = this.scope, factory: (String) -> LocalConnection = { local }) =
        ApplicationController(scope, store, localFactory = factory)
    suspend fun idle(controller: ApplicationController) = withTimeout(5000) { controller.state.first { !it.busy } }
    fun close(controller: ApplicationController) {
        controller.disconnect()
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
        local.close()
        directory.toFile().deleteRecursively()
    }
}
