package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.*
import kotlinx.serialization.SerializationException
import org.viptv.app.connection.*
import org.viptv.app.state.*
import uniffi.viptv_core.CoreException
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.*

class LocalConnectionRestoreTest {
    private class Vault : SecretStore {
        val values = ConcurrentHashMap<String, String>()
        @Volatile var refuses: Exception? = null
        override fun get(key: String) = values[key]
        override fun put(key: String, value: String) { refuses?.let { throw it }; values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }
    private fun device(path: String, vault: Vault) = NativeLocalConnection(path, vault,
        HttpClient(MockEngine { error("Local startup must not perform provider HTTP") }) { configureTransport() })

    @Test fun enteringLocalModeFinishesRememberingBeforePublishingAnInteractiveProfilePicker() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("viptv-local-commit-"); val path = dir.resolve("local.sqlite").toString()
        val vault = Vault(); val nativeStore = NativeRemoteSessionStore { vault }
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val store = object : RemoteSessionStore by nativeStore {
            override suspend fun rememberLocalConnection() {
                entered.complete(Unit); release.await(); nativeStore.rememberLocalConnection()
            }
        }
        val controller = ApplicationController(this, store, localFactory = { device(it, vault) })
        try {
            controller.useLocal(path); val entering = requireNotNull(controller.job)
            withTimeout(WAIT_TIMEOUT) { entered.await() }
            assertTrue(controller.state.value.busy, "A fast profile click must not cancel saving the local connection")
            assertEquals(Screen.Connect, controller.state.value.screen)
            controller.selectProfile("default")
            assertSame(entering, controller.job)
            release.complete(Unit); entering.join()
            assertEquals(SavedConnection.Local, nativeStore.savedConnection())
            assertEquals(Screen.Profiles, controller.state.value.screen)
            assertFalse(controller.state.value.busy)
        } finally { release.complete(Unit); controller.job?.cancelAndJoin(); controller.disconnect(); dir.toFile().deleteRecursively() }
    }

    @Test fun oneVaultRecordRetainsLegacyRemoteSessionsAndAtomicallySelectsLocalOrRemote() = runBlocking {
        val vault = Vault()
        vault.values["remote-session-v1"] = """{"origin":"https://fixture.example","refreshToken":"legacy-r1"}"""
        val first = NativeRemoteSessionStore { vault }
        assertEquals("legacy-r1", first.read()?.refreshToken)
        first.rememberLocalConnection()
        val next = NativeRemoteSessionStore { vault }
        assertEquals(SavedConnection.Local, next.savedConnection()); assertNull(next.read())
        assertEquals(1, vault.values.size)
        next.save(SavedRemoteSession("https://next.example", "r2"))
        assertEquals(SavedConnection.Remote(SavedRemoteSession("https://next.example", "r2")), first.savedConnection())
        first.clear(); assertEquals(SavedConnection.None, next.savedConnection())
    }

    @Test fun coldLocalRestoreKeepsDatabaseAndPinGateWithoutRememberingPrivateProfileSelection() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("viptv-local-restore-"); val path = dir.resolve("local.sqlite").toString()
        val vault = Vault(); val store = NativeRemoteSessionStore { vault }
        fun controller() = ApplicationController(this, store, localFactory = { device(it, vault) },
            remoteFactory = { _, _ -> error("Remembered local mode opened a remote connection") })
        val first = controller(); var second: ApplicationController? = null
        try {
            first.useLocal(path); requireNotNull(first.job).join()
            assertEquals(SavedConnection.Local, store.savedConnection())
            val local = requireNotNull(first.local)
            local.setProfilePin("default", "", "1234")
            local.updateProfilePreferences("default", 0, ProfilePreferences(preferred_audio_language = "fr"))
            first.disconnect()
            assertEquals(SavedConnection.Local, store.savedConnection(), "Activity/controller disposal must not forget local mode")
            second = controller().also { it.restore(path); requireNotNull(it.job).join() }
            assertEquals(Screen.Profiles, second.state.value.screen)
            assertTrue(second.state.value.localMode)
            assertTrue(second.state.value.profiles.single().locked)
            assertNull(second.state.value.selectedProfile); assertNull(second.state.value.home)
            assertEquals("fr", requireNotNull(second.local).profilePreferences("default").preferences.preferred_audio_language)
            second.selectProfile("default")
            assertEquals(Screen.ProfilePin, second.state.value.screen)
            assertNull(second.state.value.selectedProfile)
            second.changeServer()
            assertEquals(Screen.Connect, second.state.value.screen)
            assertEquals(SavedConnection.Local, store.savedConnection())
            second.returnToServer()
            assertEquals(Screen.ProfilePin, second.state.value.screen, "The way back does not skip the PIN")
            assertNull(second.state.value.selectedProfile)
        } finally { first.disconnect(); second?.disconnect(); dir.toFile().deleteRecursively() }
    }

    @Test fun anotherServerTakesOverFromThisDeviceOnceItSignedIn() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("viptv-local-change-"); val path = dir.resolve("local.sqlite").toString()
        val vault = Vault(); val store = NativeRemoteSessionStore { vault }; val servers = OutageServers()
        val controller = ApplicationController(this, store, localFactory = { device(it, vault) }, remoteFactory = { origin, storage ->
            RemoteConnection(origin, storage, HttpClient(MockEngine { servers.answer(this, it) }) { configureTransport() }, browserMode = false) })
        try {
            controller.useLocal(path); requireNotNull(controller.job).join()
            controller.changeServer()
            controller.connect(TYPO_SERVER, "alex", "a long password"); requireNotNull(controller.job).join()
            assertNotNull(controller.state.value.error)
            assertEquals(SavedConnection.Local, store.savedConnection(), "A typo keeps this device")
            controller.connect(NEW_SERVER, "alex", "a long password"); requireNotNull(controller.job).join()
            assertEquals("n1", controller.state.value.selectedProfile)
            assertFalse(controller.state.value.localMode)
            assertEquals(NEW_SERVER, (store.savedConnection() as SavedConnection.Remote).session.origin)
            assertTrue(Files.exists(dir.resolve("local.sqlite")), "Changing the server does not delete this device's data")
        } finally { controller.job?.cancelAndJoin(); controller.disconnect(); dir.toFile().deleteRecursively() }
    }

    @Test fun aStartWithoutSecureStorageSaysSoAndTheNextOneInstallsTheDefaultAddon() = runBlocking<Unit> {
        for (refusal in listOf(CoreException.Bridge(), IllegalStateException("no key store"))) for (remembered in listOf(false, true)) {
            val what = "${refusal::class.simpleName}, ${if (remembered) "remembered" else "chosen"}"
            val dir = Files.createTempDirectory("viptv-local-vault-"); val path = dir.resolve("local.sqlite").toString()
            val addresses = Vault(); val saved = Vault(); val store = NativeRemoteSessionStore { saved }
            if (remembered) store.rememberLocalConnection()
            val controller = ApplicationController(this, store, localFactory = { file -> openLocalConnectionOffMain(file) { device(it, addresses) } })
            suspend fun start() { if (remembered) controller.restore(path) else controller.useLocal(path); requireNotNull(controller.job).join() }
            try {
                addresses.refuses = refusal
                repeat(2) {
                    start()
                    assertEquals(SECURE_STORAGE_UNAVAILABLE, controller.state.value.error, what)
                    assertEquals(Screen.Connect, controller.state.value.screen, what)
                    assertFalse(controller.state.value.busy || controller.state.value.localMode, what)
                    assertEquals(if (remembered) SavedConnection.Local else SavedConnection.None, store.savedConnection(), what)
                }
                addresses.refuses = null
                start()
                assertNull(controller.state.value.error, what)
                assertTrue(controller.state.value.localMode, what)
                assertEquals(listOf("Cinemeta"), requireNotNull(controller.local).addons().map { it.name }, what)
                assertEquals(SavedConnection.Local, store.savedConnection(), what)
            } finally { controller.job?.cancelAndJoin(); controller.disconnect(); dir.toFile().deleteRecursively() }
        }
    }

    @Test fun aLocalStartThatFailsNamesThisDeviceAndNeverAServer() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("viptv-local-unopened-"); val path = dir.resolve("local.sqlite").toString()
        val vault = Vault(); val native = device(path, vault)
        fun answering(failure: Exception) = object : LocalConnection by native {
            override suspend fun bootstrap(profile: String?): Bootstrap = throw failure
            override fun close() = Unit
        }
        val starts = mapOf<String, (String) -> LocalConnection>(
            "a folder where the data should be" to { device(dir.toString(), vault) },
            "an engine that does not load" to { error("no engine") },
            "an address nobody can parse" to { answering(IllegalArgumentException("address")) },
            "data nobody can read" to { answering(SerializationException("profiles")) })
        try {
            for ((what, open) in starts) for (remembered in listOf(false, true)) {
                val saved = Vault(); val store = NativeRemoteSessionStore { saved }
                if (remembered) store.rememberLocalConnection()
                val controller = ApplicationController(this, store, localFactory = { openLocalConnectionOffMain(it, open) })
                if (remembered) controller.restore(path) else controller.useLocal(path)
                requireNotNull(controller.job).join()
                assertEquals(LOCAL_NOT_OPENED, controller.state.value.error, what)
                assertEquals(Screen.Connect, controller.state.value.screen, what)
                controller.disconnect()
            }
        } finally { native.close(); dir.toFile().deleteRecursively() }
    }

    @Test fun aCancelledLocalOpenClosesTheEngineItOpened() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("viptv-local-open-cancel-"); val path = dir.resolve("local.sqlite").toString()
        val vault = Vault()
        val native = device(path, vault)
        var closed = 0
        val opened = object : LocalConnection by native {
            override fun close() { closed++; native.close() }
        }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val opening = launch {
            openLocalConnectionOffMain(path) {
                entered.complete(Unit)
                runBlocking { release.await() }
                opened
            }
        }
        try {
            withTimeout(WAIT_TIMEOUT) { entered.await() }
            opening.cancel()
            release.complete(Unit)
            opening.join()
            assertTrue(opening.isCancelled)
            assertEquals(1, closed, "the engine opened for a caller that left must be closed once")
        } finally {
            release.complete(Unit)
            opening.cancelAndJoin()
            native.close()
            dir.toFile().deleteRecursively()
        }
    }

    @Test fun canceledLocalBootstrapCannotRevealLateProfiles() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("viptv-local-cancel-"); val path = dir.resolve("local.sqlite").toString()
        val vault = Vault(); val store = NativeRemoteSessionStore { vault }; store.rememberLocalConnection()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val native = device(path, vault)
        val slow = object : LocalConnection by native {
            override suspend fun bootstrap(profile: String?): Bootstrap {
                entered.complete(Unit)
                withContext(NonCancellable) { release.await() }
                return Bootstrap(listOf(Profile("private", "Private", null)), null, null)
            }
        }
        val controller = ApplicationController(this, store, localFactory = { slow })
        try {
            controller.restore(path); val restoring = requireNotNull(controller.job)
            withTimeout(WAIT_TIMEOUT) { entered.await() }
            controller.disconnect(); release.complete(Unit); restoring.join()
            assertEquals(Screen.Connect, controller.state.value.screen)
            assertTrue(controller.state.value.profiles.isEmpty()); assertNull(controller.local)
            assertEquals(SavedConnection.Local, store.savedConnection())
        } finally { release.complete(Unit); controller.disconnect(); native.close(); dir.toFile().deleteRecursively() }
    }
}
