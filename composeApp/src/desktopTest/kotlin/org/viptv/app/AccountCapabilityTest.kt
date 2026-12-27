package org.viptv.app

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.features.settings.SettingsRoute
import org.viptv.app.state.*
import org.viptv.app.theme.ViptvTheme
import org.junit.Rule
import kotlin.test.*
import org.viptv.app.components.ServerMessages

@OptIn(ExperimentalComposeUiApi::class)
class AccountCapabilityTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private object NoSavedSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class Server(private val capabilities: String?, private val accountRole: String,
        private val sessionRole: String, browser: Boolean,
        private val devices: Pair<HttpStatusCode, String> = HttpStatusCode.OK to accountFixture) : AutoCloseable {
        val paths = EngineRequests<String>()
        val writes = EngineRequests<String>()
        private val json = headersOf(HttpHeaders.ContentType, "application/json")
        private val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            paths += path
            if (request.method != HttpMethod.Get) writes += "${request.method.value} $path"
            when {
                request.method == HttpMethod.Patch && path.startsWith("/api/account/devices/") ->
                    respond("""{"device":{"id":"other-family","name":"Den TV","kind":"device","created_at":1791896400,"current":false,"can_sign_out":true}}""", headers = json)
                else -> when (path) {
                    "/api/auth/me" -> respond("""{"account":{"id":"1","username":"viewer","name":"Viewer","role":"$accountRole"},"role":"$sessionRole"""" +
                        (capabilities?.let { ""","capabilities":$it""" } ?: "") + "}", headers = json)
                    "/api/account/devices" -> respond(devices.second, devices.first, headers = json)
                    "/api/profiles/1/integrations" -> respond(ownedAddonConfiguration, headers = json)
                    "/api/addons" -> respond("""{"items":[{"id":1,"name":"Owned add-on","enabled":true}],"next_cursor":null}""", headers = json)
                    else -> respond("{}", headers = json)
                }
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", NoSavedSession, client, browserMode = browser)
        override fun close() = remote.close()
    }

    private class Host(capabilities: String?, accountRole: String = "owner", sessionRole: String = accountRole,
        devices: Pair<HttpStatusCode, String> = HttpStatusCode.OK to accountFixture, initialSection: String? = null,
        private val browser: Boolean = false) : AutoCloseable {
        val server = Server(capabilities, accountRole, sessionRole, browser = browser, devices)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, NoSavedSession).also {
            it.connection = server.remote
            it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1", settingsEntrySection = initialSection)
        }
        private var frame = 0L
        private val scene = ImageComposeScene(390, 1600, Density(1f)) {
            val state by controller.state.collectAsState()
            ViptvTheme { SettingsRoute(state, controller, browser = browser, television = false, compact = true) }
        }

        fun render(times: Int = 12) = repeat(times) { scene.render(frame++ * 16_666_667L).close() }

        fun waitFor(condition: () -> Boolean) {
            while (true) {
                frame = scene.renderUntil(from = frame, what = "the account page (requests ${server.paths.joinToString()}; " +
                    "identity=${controller.state.value.accountIdentity}, loaded=${controller.state.value.addonsLoaded}, " +
                    "busy=${controller.state.value.busy}, addons=${controller.state.value.addons.map { it.name }})", condition = condition)
                render(1)
                if (condition()) return
            }
        }

        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        fun shows(value: String) = nodes().any { holds(it, value) }
        fun texts() = nodes().flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        fun click(value: String) {
            frame = scene.clickWhenReady(what = "a clickable '$value'", from = frame) {
                nodes().firstOrNull { holds(it, value) && it.config.contains(SemanticsActions.OnClick) }
            }
            render()
        }

        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun holds(node: SemanticsNode, value: String) =
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == value } == true ||
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it == value } == true

        override fun close() { scene.close(); scope.cancel(); server.close() }
    }

    @Test fun anOwnerShowsOwnerRowsAndLoadsTheDeviceListOnce() {
        Host("""{"manage_account":true}""", accountRole = "owner", sessionRole = "owner").use { ui ->
            ui.render()
            ui.waitFor { ui.controller.state.value.manageAccount && ui.shows("Devices & sessions") }
            assertTrue(ui.shows("Household PIN"), "An owner keeps the household PIN row")
            assertTrue(ui.shows("Delete account"), "An owner keeps the self-service delete row")
            ui.click("Devices & sessions")
            ui.waitFor { ui.server.paths.count { it == "/api/account/devices" } > 0 && ui.shows("Living room TV") }
            assertEquals(1, ui.server.paths.count { it == "/api/account/devices" }, "The page loads the list once")
            assertTrue(ui.shows("Living room TV"))
            assertTrue(ui.shows("More"), "An owner can open a device's actions")
        }
    }

    @Test fun aMemberOnAnOlderServerReadsDevicesAndOffersTheListsOwnActions() {
        Host("""{"manage_account":false}""", accountRole = "member", sessionRole = "member").use { ui ->
            ui.render()
            ui.waitFor { ui.shows("Devices & sessions") }
            assertTrue(ui.shows("Devices & sessions"), "A member still reads the devices list")
            assertTrue(ui.shows("Household PIN"), "A member reads the household PIN status")
            assertTrue(ui.shows("Delete account"), "Any account session keeps the self-service delete row")
            ui.click("Devices & sessions")
            ui.waitFor { ui.shows("Living room TV") }
            assertTrue(ui.shows("More"), "the device list's can_sign_out decides, and the server answers the write")
            assertTrue(ui.shows("Sign out of all devices"))
        }
    }

    @Test fun anExplicitMemberIntegrationCapabilityOffersOwnAddonsWithoutAccountAdministration() {
        Host("""{"manage_account":false,"manage_integrations":true}""", accountRole = "member", initialSection = "Add-ons", browser = true).use { ui ->
            ui.waitFor { ui.controller.state.value.accountIdentity != null && ui.shows("Owned add-on") && !ui.controller.state.value.busy }
            assertTrue(ui.shows("Owned add-on"))
            assertTrue(ui.shows("Add an add-on"))
            assertFalse(ui.shows("Add-on management is not available on this connection."))
            assertFalse(ui.controller.state.value.manageAccount)
            assertFalse(ui.controller.state.value.accountOwner)
        }
    }

    @Test fun aReadOnlyMemberStillReadsOwnedAddonInventory() {
        Host("""{"manage_account":false,"manage_integrations":false}""", accountRole = "member", initialSection = "Add-ons", browser = true).use { ui ->
            ui.waitFor { ui.controller.state.value.accountIdentity != null && ui.shows("Owned add-on") && !ui.controller.state.value.busy }
            assertTrue(ui.shows("Owned add-on"))
            assertTrue(ui.shows("Add-on management is not available on this connection."))
            assertFalse(ui.shows("No add-ons installed."))
            assertFalse(ui.shows("Add an add-on"))
            assertFalse(ui.shows("Remove"))
        }
    }

    private suspend fun RemoteConnection.readAccess(): AccountAccess { accountIdentity(); return accountAccess!! }

    @Test fun ownIntegrationAuthorityIsExplicitAndDoesNotGrantGlobalAdministration(): Unit = runBlocking {
        Server("""{"manage_account":false,"manage_integrations":true}""", "member", "member", browser = false).use { server ->
            val access = server.remote.readAccess()
            assertTrue(access.managesSources)
            assertFalse(access.manageAccount)
        }
        Server("""{"manage_account":true,"manage_integrations":false}""", "owner", "owner", browser = false).use { server ->
            assertFalse(server.remote.readAccess().managesSources)
        }
        Server("""{"manage_account":true}""", "owner", "owner", browser = false).use { server ->
            assertTrue(server.remote.readAccess().managesSources)
        }
        Server("""{"manage_account":true}""", "member", "member", browser = false).use { server ->
            assertFalse(server.remote.readAccess().managesSources)
        }
        Server("""{"manage_account":true,"manage_integrations":true}""", "owner", "device", browser = false).use { server ->
            assertTrue(server.remote.readAccess().managesSources, "a paired session follows the server's flag")
        }
    }

    @Test fun aBrowserMemberCanRefreshIdentityWithoutGlobalManagement(): Unit = runBlocking {
        Server("""{"manage_account":false,"manage_integrations":true}""", "member", "member", browser = true).use { server ->
            server.remote.accountIdentity()
            server.remote.accountIdentity()
            assertEquals(2, server.paths.count { it == "/api/auth/me" })
            assertFalse(server.remote.accountManagementEnabled)
        }
    }

    @Test fun anInventoryRefreshCannotDiscardCurrentAccountAuthority(): Unit = runBlocking {
        withTimeout(10_000) {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val inventoryRead = CompletableDeferred<Unit>()
            val client = HttpClient(MockEngine { request ->
                val body = when (request.url.encodedPath) {
                    "/api/auth/me" -> {
                        entered.complete(Unit); release.await()
                        """{"account":{"id":"1","username":"member","name":"Member","role":"member"},"role":"member","capabilities":{"manage_account":false,"manage_integrations":true}}"""
                    }
                    "/api/profiles/1/integrations" -> ownedAddonConfiguration
                    "/api/addons" -> {
                        inventoryRead.complete(Unit)
                        """{"items":[{"id":1,"name":"Owned add-on","enabled":true}],"next_cursor":null}"""
                    }
                    else -> "{}"
                }
                respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }) { configureTransport() }
            val remote = RemoteConnection("https://watch.example", NoSavedSession, client, browserMode = true)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val controller = ApplicationController(scope, NoSavedSession).also {
                it.connection = remote
                it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1")
            }
            try {
                controller.refreshAccountAccess(); entered.await()
                controller.refreshAddons(); inventoryRead.await()
                release.complete(Unit)
                scope.coroutineContext[Job]!!.children.toList().joinAll()
                assertNotNull(controller.state.value.accountIdentity)
                assertTrue(controller.state.value.managesOwnIntegrations)
                assertFalse(controller.state.value.manageAccount)
            } finally { release.complete(Unit); scope.cancel(); remote.close() }
        }
    }

    @Test fun aProfileSwitchRejectsAnOlderInFlightIntegrationAuthorityRead(): Unit = runBlocking {
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val client = HttpClient(MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/auth/me" -> {
                    entered.complete(Unit); release.await()
                    """{"account":{"id":"1","username":"owner","name":"Owner","role":"owner"},"role":"owner","csrf_token":"older-profile-csrf","capabilities":{"manage_account":true,"manage_integrations":true}}"""
                }
                "/api/bootstrap" -> """{"identity":{"role":"device","profile_id":"2","profiles":[],"csrf_token":"current-profile-csrf"},"capabilities":{"manage_account":false,"manage_integrations":false}}"""
                "/api/profiles/2/integrations" -> { assertEquals("current-profile-csrf", request.headers["x-csrf-token"]); "{}" }
                else -> "{}"
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", NoSavedSession, client, browserMode = false)
        try {
            val read = async { remote.accountIdentity() }
            entered.await(); remote.switchProfile("2")
            assertEquals(false, remote.integrationManagementEnabled, "A pending profile cannot use the legacy-owner fallback")
            remote.bootstrap(); release.complete(Unit); read.await()
            assertEquals("device", remote.accountRole)
            assertEquals(false, remote.integrationManagementEnabled)
            remote.call("/api/profiles/2/integrations", HttpMethod.Put)
        } finally { release.complete(Unit); remote.close() }
    }

    @Test fun aBrowserMemberOwnAddonWriteUsesTheFreshIdentityCsrfWithoutGlobalAuthority(): Unit = runBlocking {
        var reads = 0
        val client = HttpClient(MockEngine { request ->
            val body = when (request.url.encodedPath) {
                "/api/auth/me" -> {
                    reads++
                    """{"account":{"id":"1","username":"member","name":"Member","role":"member"},"role":"member","csrf_token":"csrf-$reads","capabilities":{"manage_account":false,"manage_integrations":true}}"""
                }
                "/api/addons" -> {
                    assertEquals(HttpMethod.Post, request.method)
                    assertEquals("csrf-2", request.headers["x-csrf-token"])
                    """{"id":1}"""
                }
                else -> {
                    if (request.method == HttpMethod.Put) assertEquals("csrf-2", request.headers["x-csrf-token"])
                    ownedAddonConfiguration
                }
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", NoSavedSession, client, browserMode = true)
        try {
            remote.accountIdentity(); remote.accountIdentity()
            remote.installAddon("1", "https://fixture.example/manifest.json")
            assertFalse(remote.accountManagementEnabled)
            assertEquals(true, remote.integrationManagementEnabled)
        } finally { remote.close() }
    }

    @Test fun aLegacyDeviceRoleNoLongerHidesTheAccountRows() {
        Host("""{"manage_account":true}""", accountRole = "owner", sessionRole = "device").use { ui ->
            ui.render()
            ui.waitFor { ui.controller.state.value.accountRole == "device" && ui.shows("Devices & sessions") }
            assertTrue(ui.shows("Household PIN"))
            assertTrue(ui.shows("Delete account"))
        }
    }

    @Test fun aRefusedDeviceListShowsOneMessageWithoutARetry() {
        Host("""{"manage_account":false}""", accountRole = "member", sessionRole = "member",
            devices = HttpStatusCode.Forbidden to """{"error":"Refused","error_code":"account_session_required"}""").use { ui ->
            ui.render()
            ui.waitFor { ui.shows("Devices & sessions") }
            ui.click("Devices & sessions")
            ui.waitFor { ui.shows(ServerMessages.REQUEST_REFUSED) }
            assertEquals(1, ui.texts().count { it.contains(ServerMessages.REQUEST_REFUSED) }, ui.texts().toString())
            assertFalse(ui.texts().any { it.contains("signed-in phone") })
            assertFalse(ui.shows("Retry"), "A refusal can never succeed")
        }
    }

    @Test fun aServerWithoutTheDeviceListKeepsItsReasonWithoutARetry() {
        Host("""{"manage_account":false}""", accountRole = "member", sessionRole = "member",
            devices = HttpStatusCode.NotFound to "{}").use { ui ->
            ui.render()
            ui.waitFor { ui.shows("Devices & sessions") }
            ui.click("Devices & sessions")
            ui.waitFor { ui.shows("Update the server to manage devices here.") }
            assertFalse(ui.shows("Retry"), "A server without the route cannot answer a retry")
        }
    }

    @Test fun theCapabilityComesFromTheServerAndFallsBackToTheAccountRole(): Unit = runBlocking {
        Server("""{"manage_account":true}""", "owner", "owner", browser = false).use { server ->
            server.remote.accountIdentity()
            assertTrue(server.remote.accountManagementEnabled, "A native account session reports the capability")
            assertTrue(server.remote.accountOwner)
            assertEquals("owner", server.remote.accountRole)
        }
        Server(null, "member", "member", browser = true).use { server ->
            server.remote.accountIdentity()
            assertTrue(server.remote.accountManagementEnabled, "An older browser server keeps the browser rule")
            assertFalse(server.remote.accountOwner)
            assertEquals("member", server.remote.accountRole)
        }
        Server("""{"manage_account":false}""", "owner", "device", browser = false).use { server ->
            server.remote.accountIdentity()
            assertFalse(server.remote.accountOwner, "A paired television is not the account owner")
            assertEquals("device", server.remote.accountRole)
        }
    }

    @Test fun aServerWithoutTheTopLevelRoleFallsBackToTheAccountRole(): Unit = runBlocking {
        val client = HttpClient(MockEngine { request ->
            val body = if (request.url.encodedPath == "/api/auth/me")
                """{"account":{"id":"1","username":"viewer","name":"Viewer","role":"owner"}}"""
            else "{}"
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", NoSavedSession, client, browserMode = false)
        try {
            remote.accountIdentity()
            assertTrue(remote.accountOwner, "An older server without the session role falls back to the account role")
            assertEquals("owner", remote.accountRole)
        } finally { remote.close() }
    }

    @Test fun aPairedTelevisionSessionDispatchesEveryOwnDeviceWrite(): Unit = runBlocking {
        Server("""{"manage_account":false}""", "owner", "device", browser = false).use { server ->
            server.remote.accountIdentity()
            assertNull(server.remote.ownAccountManagementReported)
            assertEquals("Den TV", server.remote.renameDevice("other-family", "Den TV").name)
            server.remote.signOutDevice("other-family")
            server.remote.signOutOtherDevices()
            server.remote.signOutAllDevices()
            assertEquals(listOf("PATCH /api/account/devices/other-family", "DELETE /api/account/devices/other-family",
                "POST /api/account/devices/sign-out-others", "DELETE /api/account/devices"), server.writes.toList(),
                "the server, not the session kind, answers each write")
        }
    }

    @Test fun aPairedTelevisionWithoutTheOwnAccountCapabilityOffersTheServersDeviceActions() {
        Host("""{"manage_account":false}""", accountRole = "member", sessionRole = "device").use { ui ->
            ui.render()
            ui.waitFor { ui.shows("Devices & sessions") }
            ui.click("Devices & sessions")
            ui.waitFor { ui.shows("Living room TV") }
            assertTrue(ui.shows("More"), "the device list's can_sign_out decides")
            assertTrue(ui.shows("Sign out of all devices"), "can_sign_out_all decides")
        }
    }

    @Test fun aMemberDeviceSignOutReachesTheServer(): Unit = runBlocking {
        Server("""{"manage_account":false,"manage_own_account":true}""", "member", "member", browser = false).use { server ->
            server.remote.accountIdentity()
            assertFalse(server.remote.accountManagementEnabled)
            server.remote.signOutDevice("other-family")
            server.remote.signOutAllDevices()
            assertEquals(2, server.paths.count { it.startsWith("/api/account/devices") })
        }
    }

    @Test fun aMemberWithTheOwnAccountCapabilitySignsOutItsOwnDevices() {
        Host("""{"manage_account":false,"manage_own_account":true}""", accountRole = "member", sessionRole = "member").use { ui ->
            ui.render()
            ui.waitFor { ui.controller.state.value.manageOwnAccount == true }
            ui.click("Devices & sessions")
            ui.waitFor { ui.shows("Living room TV") }
            assertTrue(ui.shows("More"), "a member opens its own devices' actions")
            assertTrue(ui.shows("Sign out of all devices"))
        }
    }
}

private const val ownedAddonConfiguration = """{"configuration":{"scope":{"connection_id":"server","account_id":"1","profile_id":"1","revision":9},"mode":"Server","name":"Profile","browsing_plugin":"stremio","assignments":[]},"connections":[{"id":"addon:1","plugin_id":"stremio","account_id":"1","name":"Owned add-on","enabled":true,"revision":3,"capabilities":["Sources"]}]}"""
