package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.*
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.*

@TestTimeout(120)
class LocalFirstRunSetupTest {
    private val secrets = object : SecretStore {
        val values = ConcurrentHashMap<String, String>()
        override fun get(key: String) = values[key]
        override fun put(key: String, value: String) { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }

    @Test fun firstRunAsksForANameAndSkipCompletesTheSeededProfileWithTheDefaultAvatar() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("viptv-local-first-run-")
        val path = directory.resolve("local.sqlite").toString()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var local: NativeLocalConnection? = null
        val controller = ApplicationController(scope, localFactory = {
            NativeLocalConnection(it, secrets, HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) }) { configureTransport() }).also { created -> local = created }
        })
        try {
            controller.useLocal(path); controller.job!!.join()
            val setup = assertNotNull(controller.state.value.profileSetup)
            assertEquals("", setup.name)
            val seeded = assertNotNull(setup.profileId)
            assertFalse(setup.canGoBack)

            controller.nameProfileSetup("Ann")
            controller.finishProfileSetup(skip = true); controller.job!!.join()

            val engine = assertNotNull(local).engine
            assertFalse(engine.profileSetupRequired())
            val card = engine.profileCards()
            assertTrue(card.contains("\"name\":\"Ann\""), card)
            assertTrue(card.contains("\"avatar_style\":\"critters\""), card)
            assertTrue(card.contains("\"avatar_choice\":1"), card)
            assertEquals(seeded, controller.state.value.selectedProfile)
        } finally { scope.cancel(); controller.job?.cancel(); local?.close(); directory.toFile().deleteRecursively() }
    }

    @Test fun addProfileInLocalModeCreatesACompleteProfileInOneCall() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("viptv-local-add-profile-")
        val local = NativeLocalConnection(directory.resolve("local.sqlite").toString(), secrets,
            HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) }) { configureTransport() })
        try {
            val created = local.createProfile("Kid", "clay", 4)
            val card = local.engine.profileCards()
            assertTrue(card.contains(created.id), card)
            assertEquals(AvatarPickOf("clay", 4), AvatarPickOf(created.avatarStyle, created.avatarChoice))
        } finally { local.close(); directory.toFile().deleteRecursively() }
    }

    private data class AvatarPickOf(val style: String?, val choice: Int?)
}
