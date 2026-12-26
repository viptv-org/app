package org.viptv.app

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.downloads.Downloads
import org.viptv.app.state.*
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveQuery
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

internal class LocalSetupFixture {
    val clock = ControllerClock()
    private val threads = if (testClass() in notOnTheControllerClock) CoroutineScope(SupervisorJob() + Dispatchers.Default) else null
    val scope = threads ?: clock.scope
    val directory = Files.createTempDirectory("viptv-local-entry-")
    val path = directory.resolve("local.sqlite").toString()
    val secrets = object : SecretStore {
        private val values = ConcurrentHashMap<String, String>()
        override fun get(key: String) = values[key]
        override fun put(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }
    val native = NativeLocalConnection(path, secrets)
    var liveReads = 0
    @Volatile var closed = false
    val local = object : LocalConnection by clock.waitingFor(native) {
        override suspend fun liveChannels(profile: String, query: LiveQuery): LivePage {
            liveReads++
            return LivePage(channels = emptyList(), groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.AVAILABLE)
        }
        override fun close() { if (!closed) { closed = true; native.close() } }
    }
    val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    fun controller(scope: CoroutineScope = this.scope, downloads: Downloads? = null, freshness: Freshness = Freshness(),
        factory: (String) -> LocalConnection = { local }) =
        ApplicationController(scope, store, localFactory = factory, downloads = downloads, freshness = freshness).also {
            it.capability = if (scope === clock.scope) { { clock.away { deviceCapability() } } } else { { DeviceCapability() } }
        }
    fun close(controller: ApplicationController) {
        controller.disconnect()
        clock.close()
        runBlocking { threads?.coroutineContext?.job?.cancelAndJoin() }
        local.close()
        directory.toFile().deleteRecursively()
    }
    private fun testClass(): String? = StackWalker.getInstance().walk { frames ->
        frames.map { it.className.substringAfterLast('.').substringBefore('$').removeSuffix("Kt") }.filter { it.endsWith("Test") }.findFirst().orElse(null)
    }
}
