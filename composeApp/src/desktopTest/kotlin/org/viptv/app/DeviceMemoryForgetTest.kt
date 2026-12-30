package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.viptv.app.connection.*
import org.viptv.app.player.TimingOffsets
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import uniffi.viptv_core.SecretStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.*

class DeviceMemoryForgetTest {
    private class SourceMemoryStoreFake(var raw: String? = null) : SourceMemoryStore {
        override fun read(): String? = raw
        override fun write(value: String) { raw = value }
    }

    private val sessions = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun show(n: Int) = Card(MediaIdentity("tt%07d".format(n), "series", emptyList()), provider_id = "catalog", title = "Show $n", badges = emptyList())
    private fun source(n: Int) = SourceCandidate("row-$n", "addon:example", "Show $n 1080p", audio_languages = listOf("en"),
        presentation = SourcePresentation(provider_name = "Example", source_id = "release-$n"))
    private fun offsetSource(n: Int) = SourceCandidate("off-$n", "addon:example", "Show $n", binge_group = "group-$n")

    private fun filled(vararg profiles: String) = SourceMemoryStoreFake().also { store ->
        val book = SourceMemoryBook(store)
        profiles.forEach { profile ->
            book.setAcross(profile, true)
            book.remember(profile, show(1), source(1))
            book.rememberAffinity(profile, "addon:example")
            book.rememberChannel(profile, "channel-1")
            book.rememberOffsets(profile, offsetSource(1), TimingOffsets(120_000, 340_000))
        }
    }

    private fun left(store: SourceMemoryStoreFake, profile: String): List<String> {
        val book = SourceMemoryBook(store)
        val decoded = decodeSourceMemory(store.raw)
        val prefix = profileMemoryPrefix(profile)
        return buildList {
            if (book.entry(profile, show(1)) != null || decoded.entries.keys.any { it.startsWith(prefix) }) add("remembered source")
            if (decoded.lastManual[profile] != null) add("last manual source")
            if (decoded.crossTitle[profile] != null) add("cross-title source")
            if (book.across(profile)) add("same source across titles")
            if (book.affinity(profile) != null) add("add-on preference")
            if (book.recentChannels(profile).isNotEmpty()) add("recent channels")
            if (decoded.offsets.keys.any { it.startsWith(prefix) }) add("sound and subtitle offsets")
        }
    }

    private fun remote(origin: String, status: HttpStatusCode = HttpStatusCode.OK, store: RemoteSessionStore = sessions) =
        remote(origin, { status }, store)

    private fun remote(origin: String, status: () -> HttpStatusCode, store: RemoteSessionStore = sessions) =
        RemoteConnection(origin, store, HttpClient(MockEngine {
            respond("{}", status(), headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }, browserMode = false)

    @Test fun signingOutLeavesNothingForTheNextServersProfileWithTheSameId() = runBlocking<Unit> {
        val store = filled("1")
        val series = savedSeriesMemory("1")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, sessions)
        controller.sourceMemory = SourceMemoryBook(store)
        controller.seriesMemory = SeriesMemoryBook(series)
        try {
            controller.connection = remote("https://first.example")
            controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1")
            controller.signOut(); controller.job!!.join()
            assertNull(controller.connection)
            assertEquals(emptyList(), left(store, "1"), "still on the device after signing out")
            assertFalse(series.remembers("1"), "still on the device after signing out")
        } finally { controller.disconnect(); scope.cancel() }
    }

    @Test fun offlineSignOutLeavesNothingForTheNextServersProfile() = runBlocking<Unit> {
        val series = savedSeriesMemory("p1")
        val sessionStore = object : RemoteSessionStore {
            var saved: SavedRemoteSession? = SavedRemoteSession("https://watch.example", "r1", "fam")
            override suspend fun savedConnection(): SavedConnection = saved?.let { SavedConnection.Remote(it) } ?: SavedConnection.None
            override suspend fun read(): SavedRemoteSession? = saved
            override suspend fun save(session: SavedRemoteSession) { saved = session }
            override suspend fun clear() { saved = null }
        }
        val controller = ApplicationController(this, sessionStore, reconnectDelays = listOf(60_000L), remoteFactory = { origin, storage ->
            val http = HttpClient(MockEngine { throw IOException("no route to host") }) { configureTransport() }
            RemoteConnection(origin, storage, http, browserMode = false)
        })
        val memory = filled("p1")
        controller.sourceMemory = SourceMemoryBook(memory)
        controller.seriesMemory = SeriesMemoryBook(series)
        try {
            controller.startOffline(Profile("p1", "Viewer", null))
            controller.navigate(Screen.Settings)
            controller.signOut()
            requireNotNull(controller.job).join()
            assertNull(controller.connection)
            assertEquals(emptyList(), left(memory, "p1"), "still on the device after offline sign-out")
            assertFalse(series.remembers("p1"), "still on the device after offline sign-out")
        } finally { controller.disconnect() }
    }

    @Test fun signingOutEveryDeviceClearsEverythingOnlyOnceTheServerAgreed() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var status = HttpStatusCode.ServiceUnavailable
        val remote = remote("https://watch.example", { status })
        try {
            val controller = ApplicationController(scope, sessions)
            controller.connection = remote
            val sourceMemory = filled("1", "2")
            controller.sourceMemory = SourceMemoryBook(sourceMemory)
            val seriesMemory = savedSeriesMemory("1", "2")
            controller.seriesMemory = SeriesMemoryBook(seriesMemory)
            controller.mutable.value = ApplicationState(screen = Screen.Settings,
                accountDevices = Json.decodeFromString<AccountDevices>(accountFixture))
            controller.signOutAllDevices(); controller.finishWork()
            assertEquals(7, left(sourceMemory, "1").size)
            assertTrue(seriesMemory.remembers("1") && seriesMemory.remembers("2"))

            status = HttpStatusCode.OK
            controller.signOutAllDevices(); controller.finishWork()
            assertNull(controller.connection)
            assertEquals(emptyList(), left(sourceMemory, "1"))
            assertEquals(emptyList(), left(sourceMemory, "2"))
            assertFalse(seriesMemory.remembers("1") || seriesMemory.remembers("2"))
        } finally { scope.cancel(); remote.close() }
    }

    @Test fun deletingTheAccountClearsEverything() = runBlocking<Unit> {
        val sessionStore = object : RemoteSessionStore {
            var saved: SavedRemoteSession? = SavedRemoteSession("https://watch.example", "fixture-refresh")
            override suspend fun read(): SavedRemoteSession? = saved
            override suspend fun save(session: SavedRemoteSession) { saved = session }
            override suspend fun clear() { saved = null }
        }
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/auth/device/refresh" -> return@MockEngine respond(
                    """{"access_token":"fixture-access","refresh_token":"fixture-rotated","session_id":"fixture-family"}""",
                    headers = headersOf(HttpHeaders.ContentType, "application/json"))
                "/api/bootstrap" -> return@MockEngine respond(
                    """{"identity":{"profiles":[],"profile_id":null},"home":null}""",
                    headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }
            respond("", HttpStatusCode.NoContent)
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", sessionStore, client, browserMode = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            remote.restore(requireNotNull(sessionStore.saved))
            val controller = ApplicationController(scope, sessionStore)
            controller.connection = remote
            val memory = filled("1", "2")
            controller.sourceMemory = SourceMemoryBook(memory)
            val series = savedSeriesMemory("1", "2")
            controller.seriesMemory = SeriesMemoryBook(series)
            controller.mutable.value = ApplicationState(screen = Screen.Settings,
                accountIdentity = AccountIdentity("1", "viewer", "Viewer Name", "owner"),
                parentSettings = ProfileManagement(
                    listOf(ServerProfile("1", "Viewer")),
                    ProfileCapabilities(FeatureAvailability("Available"), FeatureAvailability("Available"), FeatureAvailability("Available"),
                        FeatureAvailability("Available"), FeatureAvailability("Unsupported"), FeatureAvailability("Available")),
                    ParentAccess(pin_configured = true, unlocked = true, restricted = false)))
            controller.deleteAccount("viewer", "fixture-password", "2468")
            controller.finishWork()
            assertEquals(emptyList(), left(memory, "1"), "still on the device after deleting the account")
            assertEquals(emptyList(), left(memory, "2"), "still on the device after deleting the account")
            assertFalse(series.remembers("1") || series.remembers("2"))
        } finally { scope.cancel(); remote.close() }
    }

    @Test fun removingAProfileClearsItsMemoryOnly() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("viptv-triage-")
        val secrets = object : SecretStore {
            val values = ConcurrentHashMap<String, String>()
            override fun get(key: String) = values[key]
            override fun put(key: String, value: String) { values[key] = value }
            override fun remove(key: String) { values.remove(key) }
        }
        val local = NativeLocalConnection(directory.resolve("local.sqlite").toString(), secrets,
            HttpClient(MockEngine { error("no provider") }) { configureTransport() })
        val store = filled("default", "other")
        val controller = ApplicationController(this)
        controller.sourceMemory = SourceMemoryBook(store)
        val series = savedSeriesMemory("default", "other")
        controller.seriesMemory = SeriesMemoryBook(series)
        controller.local = local
        try {
            local.engine.createProfile("other", "Other", null, null)
            controller.mutable.value = ApplicationState(screen = Screen.ProfileEdit, localMode = true, selectedProfile = "default", profileToEdit = "default",
                profiles = listOf(Profile("default", "Default", null, true), Profile("other", "Other", null, false)))
            controller.deleteProfile(""); controller.finishWork()
            assertEquals(listOf("other"), controller.state.value.profiles.map { it.id })
            assertEquals(7, left(store, "other").size)
            assertEquals(emptyList(), left(store, "default"), "still on the device after removing the profile")
            assertTrue(series.remembers("other"))
            assertFalse(series.remembers("default"), "still on the device after removing the profile")
        } finally { controller.job?.cancelAndJoin(); controller.libraryHydration?.cancelAndJoin(); local.close(); directory.toFile().deleteRecursively() }
    }

    @Test fun removingTheProfileFromItsOwnPageClearsItsMemoryOnly() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("viptv-profile-page-")
        val secrets = object : SecretStore {
            val values = ConcurrentHashMap<String, String>()
            override fun get(key: String) = values[key]
            override fun put(key: String, value: String) { values[key] = value }
            override fun remove(key: String) { values.remove(key) }
        }
        val local = NativeLocalConnection(directory.resolve("local.sqlite").toString(), secrets,
            HttpClient(MockEngine { error("no provider") }) { configureTransport() })
        val store = filled("default", "other")
        val controller = ApplicationController(this)
        controller.local = local
        controller.sourceMemory = SourceMemoryBook(store)
        val series = savedSeriesMemory("default", "other")
        controller.seriesMemory = SeriesMemoryBook(series)
        try {
            local.engine.createProfile("other", "Other", null, null)
            controller.mutable.value = ApplicationState(screen = Screen.Settings, localMode = true, selectedProfile = "default",
                profiles = listOf(Profile("default", "Default", null, true), Profile("other", "Other", null, false)))
            controller.deleteSelectedProfile(""); controller.finishWork()
            assertEquals(listOf("other"), controller.state.value.profiles.map { it.id })
            assertEquals(7, left(store, "other").size)
            assertEquals(emptyList(), left(store, "default"), "still on the device after removing the profile")
            assertTrue(series.remembers("other"))
            assertFalse(series.remembers("default"), "still on the device after removing the profile")
        } finally { controller.job?.cancelAndJoin(); controller.libraryHydration?.cancelAndJoin(); local.close(); directory.toFile().deleteRecursively() }
    }

    @Test fun changingServerClearsThisDeviceOnlyOnceAnotherServerSignedIn() = ControllerClock().use { clock ->
        val servers = OutageServers()
        val store = filled("p1", "p2")
        val series = savedSeriesMemory("p1", "p2")
        val controller = ApplicationController(clock.scope, OutageStore(), remoteFactory = { origin, storage ->
            RemoteConnection(origin, storage, clock.server { servers.answer(this, it) }, browserMode = false) })
        controller.sourceMemory = SourceMemoryBook(store)
        controller.seriesMemory = SeriesMemoryBook(series)
        fun signIn(server: String) {
            controller.connect(server, "alex", "a long password")
            clock.until("the answer of $server") { !controller.state.value.busy }
        }
        signIn(OLD_SERVER)
        controller.changeServer()
        signIn(TYPO_SERVER)
        assertNotNull(controller.state.value.error)
        controller.returnToServer()
        clock.settle()
        assertEquals("p1", controller.state.value.selectedProfile)
        assertEquals(7, left(store, "p1").size)
        assertTrue(series.remembers("p1") && series.remembers("p2"))
        controller.changeServer()
        signIn(NEW_SERVER)
        assertEquals("n1", controller.state.value.selectedProfile)
        assertEquals(emptyList(), left(store, "p1") + left(store, "p2"))
        assertFalse(series.remembers("p1") || series.remembers("p2"))
        controller.disconnect()
    }

    @Test fun everyPerProfileMemoryIsRegisteredAndCleared() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val sessionStore = object : RemoteSessionStore {
            val forgotten = RecordedList<String>()
            var allCleared = 0
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
            override suspend fun forgetProfileMemory(profile: String) { forgotten += profile }
            override suspend fun clearDeviceMemory() { allCleared++ }
        }
        val controller = ApplicationController(scope, sessionStore)
        try {
            val fields = ApplicationController::class.java.declaredFields
                .onEach { it.isAccessible = true }
                .filter { ProfileMemory::class.java.isAssignableFrom(it.type) }
            val registered = controller.profileMemories()
            val missing = fields.filter { field -> registered.none { it === field.get(controller) } }.map { it.name }
            assertEquals(emptyList(), missing, "add every per-profile memory field to profileMemories() so forgetProfileMemory and forgetAllDeviceMemory clear it")

            val store = filled("1", "2")
            controller.sourceMemory = SourceMemoryBook(store)
            val series = savedSeriesMemory("1", "2")
            controller.seriesMemory = SeriesMemoryBook(series)
            controller.forgetProfileMemory("1")
            assertEquals(emptyList(), left(store, "1"))
            assertEquals(7, left(store, "2").size)
            assertFalse(series.remembers("1"))
            assertTrue(series.remembers("2"))
            assertEquals(listOf("1"), sessionStore.forgotten)
            controller.forgetAllDeviceMemory()
            assertEquals(emptyList(), left(store, "2"))
            assertFalse(series.remembers("2"))
            assertEquals(1, sessionStore.allCleared)
        } finally { controller.disconnect(); scope.cancel() }
    }

    @Test fun everyPerProfileMemoryBookImplementsProfileMemory() {
        val state = File("src/commonMain/kotlin/org/viptv/app/state")
        assertTrue(state.isDirectory, "run from the composeApp module: ${File(".").absolutePath}")
        val declared = Regex("""class\s+(\w*MemoryBook)\b""")
        val implement = Regex("""class\s+\w*MemoryBook\b[^\n]*:\s*[^\n{]*\bProfileMemory\b""")
        val offenders = state.listFiles().orEmpty().filter { it.isFile && it.extension == "kt" && declared.containsMatchIn(it.readText()) && !implement.containsMatchIn(it.readText()) }
            .map { it.name }
        assertEquals(emptyList(), offenders, "make every per-profile memory store implement ProfileMemory and clear it from ApplicationController")
    }

    @Test fun theSessionStoreClearsOnlyTheProfilesMemoryItOwns() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("viptv-session-memory-")
        val preferences = DesktopSessionPreferencesStore(directory)
        val vault = object : SecretStore {
            val values = ConcurrentHashMap<String, String>()
            override fun get(key: String) = values[key]
            override fun put(key: String, value: String) { values[key] = value }
            override fun remove(key: String) { values.remove(key) }
        }
        val store = NativeRemoteSessionStore(remembersNavigation = true, preferencesFactory = { preferences }) { vault }
        try {
            store.saveNavigation("a", SavedNavigation("Discover"))
            store.saveNavigation("b", SavedNavigation("Home"))
            store.saveRecentSearches("a", listOf("dune"))
            store.saveRecentSearches("b", listOf("andor"))
            store.saveLastProfile(Profile("a", "A", null))
            store.forgetProfileMemory("a")
            assertNull(store.navigation("a"))
            assertEquals("Home", store.navigation("b")?.screen)
            assertEquals(emptyList(), store.recentSearches("a"))
            assertEquals(listOf("andor"), store.recentSearches("b"))
            assertNull(store.lastProfile())
            store.clearDeviceMemory()
            assertNull(store.navigation("b"))
            assertEquals(emptyList(), store.recentSearches("b"))
        } finally { store.clear(); directory.toFile().deleteRecursively() }
    }

    @Test fun anExpiredSessionOrLostConnectionKeepsTheMemory() = runBlocking<Unit> {
        val store = filled("1", "2")
        val series = savedSeriesMemory("1", "2")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, sessions)
        controller.sourceMemory = SourceMemoryBook(store)
        controller.seriesMemory = SeriesMemoryBook(series)
        val remote = remote("https://watch.example")
        try {
            controller.connection = remote
            controller.expireSession(remote, null)
            assertEquals(7, left(store, "1").size)
            assertEquals(7, left(store, "2").size)
            assertTrue(series.remembers("1") && series.remembers("2"))

            controller.connection = remote("https://watch.example")
            controller.disconnect()
            assertEquals(7, left(store, "1").size)
            assertTrue(series.remembers("1"))
        } finally { controller.disconnect(); scope.cancel() }
    }
}
