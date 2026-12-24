package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DesktopRemoteSessionStore
import org.viptv.app.connection.DesktopSessionPreferencesStore
import org.viptv.app.connection.NativeRemoteSessionStore
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.SavedNavigation
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SessionPreferenceStore
import org.viptv.app.connection.configureTransport
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.Screen
import org.viptv.app.state.clearRecentSearches
import org.viptv.app.state.connect
import org.viptv.app.state.disconnect
import org.viptv.app.state.navigate
import org.viptv.app.state.restore
import org.viptv.app.state.search
import org.viptv.app.state.signOut
import org.viptv.app.state.submitSearch
import uniffi.viptv_core.SecretStore
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopKeychainIsolationTest {
    private class RecordingVault(private val failAll: Boolean = false) : SecretStore {
        val values = ConcurrentHashMap<String, String>()
        val calls = EngineRequests<String>()

        override fun get(key: String): String? {
            calls += "get:$key"
            if (failAll) error("keychain locked")
            return values[key]
        }

        override fun put(key: String, value: String) {
            calls += "put:$key"
            if (failAll) error("keychain locked")
            values[key] = value
        }

        override fun remove(key: String) {
            calls += "remove:$key"
            if (failAll) error("keychain locked")
            values.remove(key)
        }
    }

    @Test
    fun desktopSessionStoreKeepsNonSecretStateOutOfTheOsVault() = runBlocking {
        val dir = Files.createTempDirectory("viptv-desktop-prefs-")
        val lock = dir.resolve("session.lock")
        val vault = RecordingVault()
        fun openStore() = DesktopRemoteSessionStore(
            delegate = NativeRemoteSessionStore(
                remembersNavigation = true,
                preferencesFactory = { DesktopSessionPreferencesStore(dir.resolve("state")) },
            ) { vault },
            lockPath = lock,
        )
        try {
            val first = openStore()
            val profile = Profile("p1", "Member", null, avatarStyle = "critters", avatarChoice = 2)
            val nav = SavedNavigation("Discover", BrowseQuery("movie", genre = "Drama"))

            first.saveNavigation("p1", nav)
            first.saveRecentSearches("p1", listOf("dune", "andor"))
            first.saveLastProfile(profile)
            assertTrue(vault.calls.isEmpty(), "Non-secret desktop preferences must never touch the OS vault: ${vault.calls}")

            val reopened = openStore()
            assertEquals(nav, reopened.navigation("p1"))
            assertEquals(listOf("dune", "andor"), reopened.recentSearches("p1"))
            assertEquals(profile, reopened.lastProfile())
            assertTrue(vault.calls.isEmpty(), "Reading desktop preferences must never touch the OS vault: ${vault.calls}")

            reopened.save(SavedRemoteSession("https://watch.example", "r1", "family-1"))
            assertEquals(listOf("put:remote-session-v1"), vault.calls.toList())
            vault.calls.clear()

            reopened.clear()
            assertEquals(listOf("remove:remote-session-v1"), vault.calls.toList())
            assertNull(openStore().navigation("p1"))
            assertTrue(openStore().recentSearches("p1").isEmpty())
            assertNull(openStore().lastProfile())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun anotherServersSignInForgetsTheProfilesEvenWithALockedVault() = runBlocking {
        val dir = Files.createTempDirectory("viptv-locked-vault-servers-")
        fun openStore() = NativeRemoteSessionStore(
            remembersNavigation = true,
            preferencesFactory = { DesktopSessionPreferencesStore(dir.resolve("state")) },
        ) { RecordingVault(failAll = true) }
        try {
            runCatching { openStore().save(SavedRemoteSession("https://home.example", "r1")) }
            openStore().saveRecentSearches("p1", listOf("harbour"))
            runCatching { openStore().save(SavedRemoteSession("https://home.example", "r2")) }
            assertEquals(listOf("harbour"), openStore().recentSearches("p1"))

            runCatching { openStore().save(SavedRemoteSession("https://away.example", "r3")) }
            assertTrue(openStore().recentSearches("p1").isEmpty())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun lockedOsVaultDoesNotRepeatKeychainAccessAcrossLoginNavigationSearchRefreshAndSignOut() = runBlocking {
        val dir = Files.createTempDirectory("viptv-locked-vault-")
        val vault = RecordingVault(failAll = true)
        val store = DesktopRemoteSessionStore(
            delegate = NativeRemoteSessionStore(
                remembersNavigation = true,
                preferencesFactory = { DesktopSessionPreferencesStore(dir.resolve("state")) },
            ) { vault },
            lockPath = dir.resolve("session.lock"),
        )
        var expireNextBootstrap = false
        var revision = 1
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            val auth = request.headers[HttpHeaders.Authorization]
            val (body, status) = when {
                path == "/api/auth/device/login" ->
                    """{"access_token":"a1","refresh_token":"r1","session_id":"family-1"}""" to HttpStatusCode.OK
                path == "/api/auth/device/refresh" -> {
                    revision++
                    """{"access_token":"a$revision","refresh_token":"r$revision","session_id":"family-1"}""" to HttpStatusCode.OK
                }
                path == "/api/auth/logout" -> """{"ok":true}""" to HttpStatusCode.OK
                path == "/api/bootstrap" -> {
                    if (expireNextBootstrap && auth == "Bearer a1") {
                        expireNextBootstrap = false
                        "{}" to HttpStatusCode.Unauthorized
                    } else {
                        """{"identity":{"profiles":[{"id":"p1","name":"Member"}],"profile_id":"p1"},"home":null}""" to HttpStatusCode.OK
                    }
                }
                path == "/api/discovery-controls" ->
                    """{"provider_id":"stremio","media_types":["movie"],"controls":[],
                        "catalogs":[{"id":"top","name":"Top","type":"movie"}],
                        "discovery":{"availability":"Available"},"search":{"availability":"Available"},
                        "filters":{"availability":"Available"},"calendar":{"availability":"Unsupported"}}""" to HttpStatusCode.OK
                path == "/api/discover" -> """{"cards":[],"complete":true}""" to HttpStatusCode.OK
                path == "/api/search" -> """{"cards":[],"complete":true}""" to HttpStatusCode.OK
                path.endsWith("/library") -> """{"cards":[],"complete":true}""" to HttpStatusCode.OK
                path.endsWith("/membership") -> """{"identities":[],"revision":1,"complete":true}""" to HttpStatusCode.OK
                else -> """{}""" to HttpStatusCode.OK
            }
            respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }

        val controller = ApplicationController(this, store, remoteFactory = { origin, storage ->
            RemoteConnection(origin, storage, client, browserMode = false)
        })
        try {
            controller.restore()
            requireNotNull(controller.job).join()
            assertEquals(listOf("get:remote-session-v1"), vault.calls.toList())
            assertNotNull(controller.state.value.error)
            vault.calls.clear()

            controller.connect("https://watch.example", "member", "password")
            requireNotNull(controller.job).join()
            controller.navigationRestoreJob?.join()
            assertEquals(Screen.Home, controller.state.value.screen)
            assertNotNull(controller.state.value.sessionNotice)
            assertEquals(
                listOf("put:remote-session-v1"),
                vault.calls.toList(),
                "Sign-in with a locked vault should attempt one session write and skip redundant follow-up reads",
            )
            vault.calls.clear()

            controller.navigate(Screen.Discover, browse = BrowseQuery("movie", genre = "Drama"))
            requireNotNull(controller.job).join()
            controller.navigationSaveJob?.join()
            controller.navigate(Screen.Search)
            requireNotNull(controller.job).join()
            controller.navigationSaveJob?.join()
            controller.search("dune")
            controller.job?.join()
            controller.submitSearch()
            controller.job?.join()
            controller.navigationSaveJob?.join()
            controller.clearRecentSearches()
            assertTrue(
                vault.calls.isEmpty(),
                "Navigation and search must not touch the OS vault: ${vault.calls}",
            )

            expireNextBootstrap = true
            requireNotNull(controller.connection).bootstrap()
            assertEquals(2, revision)
            assertTrue(
                vault.calls.isEmpty(),
                "Refreshing a never-persisted session must not re-hit the locked OS vault: ${vault.calls}",
            )

            controller.signOut()
            requireNotNull(controller.job).join()
            assertEquals(Screen.Connect, controller.state.value.screen)
            assertNull(controller.connection)
            assertTrue(
                vault.calls.isEmpty(),
                "Signing out of a never-persisted session must not touch the locked OS vault: ${vault.calls}",
            )
        } finally {
            controller.disconnect()
            client.close()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun cancelledNavigationSaveDoesNotWriteAfterReadCompletes() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = EngineRequests<String>()
        val preferences = object : SessionPreferenceStore {
            override fun get(key: String): String? {
                entered.complete(Unit)
                runBlocking { release.await() }
                return null
            }

            override fun put(key: String, value: String) {
                writes += key
            }

            override fun remove(key: String) = Unit
        }
        val store = NativeRemoteSessionStore(
            remembersNavigation = true,
            preferencesFactory = { preferences },
        ) { RecordingVault() }

        val job = launch {
            store.saveNavigation("p1", SavedNavigation("Discover", BrowseQuery("movie")))
        }
        entered.await()
        job.cancel()
        release.complete(Unit)
        job.join()
        assertTrue(writes.isEmpty(), "Cancelled navigation save must not write after the read unblocks")
    }
}
