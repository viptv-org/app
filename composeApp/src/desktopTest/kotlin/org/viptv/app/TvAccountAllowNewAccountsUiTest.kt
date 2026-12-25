package org.viptv.app

import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.*
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.settings.*
import org.viptv.app.state.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class TvAccountAllowNewAccountsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    @Test fun tvOwnerSeesAllowNewAccountsReadOnlyWithOnAndOffNotes() {
        var allow by mutableStateOf(true)
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvSettingsFixture(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, null,
                    initialSection = TvSettingsSection.Account,
                    account = TvAccountInfo("Owner Name", "owner", "owner", allowNewAccounts = allow))
            }
        }
        try {
            var frame = 0L
            repeat(16) { scene.render(frame++ * 16_666_667L).close() }
            val onRow = assertNotNull(nodes(scene).firstOrNull {
                text(it) == "Allow new accounts $allowNewAccountsOnNote On"
            }, "missing on row: ${texts(scene)}")
            assertFalse(onRow.config.contains(SemanticsActions.OnClick))
            assertNull(onRow.config.getOrNull(SemanticsProperties.ToggleableState))
            val onTexts = texts(scene)
            assertTrue(onTexts.indexOf("Allow new accounts $allowNewAccountsOnNote On") < onTexts.indexOf(tvAccountSecurityNote))

            allow = false
            repeat(16) { scene.render(frame++ * 16_666_667L).close() }
            assertTrue(nodes(scene).any { text(it) == "Allow new accounts $allowNewAccountsOffNote Off" }, texts(scene).toString())
        } finally { scene.close() }
    }

    @Test fun tvMemberHidesAllowNewAccountsAndNeverFetchesAdminSettings() {
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val paths = EngineRequests<String>()
        val remote = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
            paths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/api/auth/me" -> respond(
                    """{"account":{"id":"2","username":"member","name":"Member Name","role":"member"},"role":"member"}""",
                    HttpStatusCode.OK, json)
                else -> respond("{}", HttpStatusCode.NotFound, json)
            }
        }) { configureTransport() }, browserMode = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, store).also {
            it.connection = remote
            it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1",
                profiles = listOf(Profile("1", "Member", null)), settingsEntrySection = "Account")
        }
        val scene = Surfaces.tv.scene(deterministicImages) {
            val state by controller.state.collectAsState()
            Surfaces.tv.Themed { SettingsRoute(state, controller, browser = false, television = true) }
        }
        try {
            scene.renderUntil(what = "TV member identity") { texts(scene).any { it == "Role Member" } }
            assertTrue(texts(scene).none { it.startsWith("Allow new accounts") })
            assertTrue(paths.none { it == "/api/auth/admin/settings" }, "TV member must not fetch admin settings: $paths")
        } finally { scene.close(); scope.cancel(); remote.close() }
    }

    @Test fun tvOwnerLoadsAllowNewAccountsAndHandles404Cleanly() {
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        run {
            val paths = EngineRequests<String>()
            val remote = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
                paths += request.url.encodedPath
                when (request.url.encodedPath) {
                    "/api/auth/me" -> respond(
                        """{"account":{"id":"1","username":"owner","name":"Owner Name","role":"owner"},"role":"owner"}""",
                        HttpStatusCode.OK, json)
                    "/api/auth/admin/settings" -> respond("""{"registration_enabled":false}""", HttpStatusCode.OK, json)
                    else -> respond("{}", HttpStatusCode.NotFound, json)
                }
            }) { configureTransport() }, browserMode = false)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val controller = ApplicationController(scope, store).also {
                it.connection = remote
                it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1",
                    profiles = listOf(Profile("1", "Owner", null)), settingsEntrySection = "Account")
            }
            val scene = Surfaces.tv.scene(deterministicImages) {
                val state by controller.state.collectAsState()
                Surfaces.tv.Themed { SettingsRoute(state, controller, browser = false, television = true) }
            }
            try {
                scene.renderUntil(what = "TV owner Allow new accounts") {
                    texts(scene).any { it == "Allow new accounts $allowNewAccountsOffNote Off" }
                }
                assertTrue(texts(scene).contains(tvAccountSecurityNote))
                assertTrue(paths.contains("/api/auth/admin/settings"))
            } finally { scene.close(); scope.cancel(); remote.close() }
        }

        run {
            val paths = EngineRequests<String>()
            val remote = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
                paths += request.url.encodedPath
                when (request.url.encodedPath) {
                    "/api/auth/me" -> respond(
                        """{"account":{"id":"1","username":"owner","name":"Owner Name","role":"owner"},"role":"owner"}""",
                        HttpStatusCode.OK, json)
                    else -> respond("{}", HttpStatusCode.NotFound, json)
                }
            }) { configureTransport() }, browserMode = false)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val controller = ApplicationController(scope, store).also {
                it.connection = remote
                it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1",
                    profiles = listOf(Profile("1", "Owner", null)), settingsEntrySection = "Account")
            }
            val scene = Surfaces.tv.scene(deterministicImages) {
                val state by controller.state.collectAsState()
                Surfaces.tv.Themed { SettingsRoute(state, controller, browser = false, television = true) }
            }
            try {
                scene.renderUntil(what = "TV owner 404 handled") {
                    texts(scene).any { it == "Role Owner" } && paths.any { it == "/api/auth/admin/settings" }
                }
                assertTrue(texts(scene).none { it.startsWith("Allow new accounts") })
                assertNull(controller.state.value.error)
            } finally { scene.close(); scope.cancel(); remote.close() }
        }
    }

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun texts(scene: ImageComposeScene) = nodes(scene).map(::text).filter { it.isNotEmpty() }
}
