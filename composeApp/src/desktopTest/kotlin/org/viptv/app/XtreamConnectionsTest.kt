package org.viptv.app

import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpRequestData
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import kotlin.test.*
import org.viptv.app.components.ServerMessages

internal const val xtreamConnectionsFixture = """{"items":[
{"id":1,"name":"Living room","enabled":true,"enable_live":true,"enable_movies":true,"enable_series":true,"credentials_encrypted":true,"refresh":{"state":"succeeded","error":null}},
{"id":2,"name":"Bedroom","enabled":true,"enable_live":true,"enable_movies":false,"enable_series":false,"credentials_encrypted":true,"refresh":{"state":"failed","error":"The provider catalog could not be refreshed."}}],"next_cursor":null}"""

private const val xtreamCreated = """{"id":3,"name":"Garage","enabled":true,"enable_live":true,"enable_movies":false,"enable_series":false,"credentials_encrypted":true,"refresh":{"state":"queued","error":null}}"""

private const val xtreamIntegrations = """{"configuration":{"scope":{"connection_id":"server","account_id":"1","profile_id":"1","revision":1},"mode":"Server","name":"Parent","assignments":[],"browsing_plugin":"stremio"},"connections":[]}"""
private const val xtreamDiscoveryControls = """{"provider_id":"stremio","media_types":["movie"],"controls":[],"discovery":{"availability":"Available"},"search":{"availability":"Available"},"filters":{"availability":"Available"},"calendar":{"availability":"Unsupported"}}"""
private const val xtreamBootstrap = """{"identity":{"profiles":[{"id":"1","name":"Parent"}],"profile_id":"1"},"home":null,"integrations":[]}"""

private fun xtreamRecord(id: Int, name: String, live: Boolean = true, movies: Boolean = true, series: Boolean = true) =
    """{"id":$id,"name":"$name","enabled":true,"enable_live":$live,"enable_movies":$movies,"enable_series":$series,"credentials_encrypted":true,"refresh":{"state":"succeeded","error":null}}"""

class XtreamConnectionsTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private data class Sent(val path: String, val method: HttpMethod, val body: JsonObject?)

    private fun ControllerClock.client(log: EngineRequests<Sent>, handle: MockRequestHandleScope.(HttpRequestData) -> io.ktor.client.request.HttpResponseData) =
        server { request ->
            val body = (request.body as? TextContent)?.text?.takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it).jsonObject }
            log.add(Sent(request.url.encodedPath, request.method, body))
            handle(request)
        }

    private fun MockRequestHandleScope.json(value: String) =
        respond(value, headers = headersOf(HttpHeaders.ContentType, "application/json"))

    @Test fun thePageListsTheAccountsConnectionsAndSendsEachWriteOnce() = ControllerClock().use { clock ->
        val log = EngineRequests<Sent>()
        val remote = RemoteConnection("https://watch.example", store, clock.client(log) { request ->
            when (request.url.encodedPath) {
                "/api/iptv/connections" -> when (request.method) {
                    HttpMethod.Get -> json(xtreamConnectionsFixture)
                    HttpMethod.Post -> json(xtreamCreated)
                    else -> error("Unexpected connection method")
                }
                "/api/iptv/connections/1" -> when (request.method) {
                    HttpMethod.Patch -> json(xtreamRecord(1, "Living room TV", live = true, movies = false, series = true))
                    HttpMethod.Delete -> json("""{"ok":true}""")
                    else -> error("Unexpected connection method")
                }
                "/api/iptv/connections/2/credentials" -> json(xtreamRecord(2, "Bedroom"))
                "/api/iptv/connections/2/refresh" -> json("""{"state":"queued","error":null}""")
                "/api/iptv/live-default" -> when (request.method) {
                    HttpMethod.Put -> json("""{"catalog_id":2}""")
                    else -> json("""{"catalog_id":1}""")
                }
                "/api/profiles/1/source-integrations" -> json("""{"revision":1,"schemas":[],"connections":[]}""")
                "/api/profiles/1/integrations" -> json(xtreamIntegrations)
                "/api/discovery-controls" -> json(xtreamDiscoveryControls)
                "/api/bootstrap" -> json(xtreamBootstrap)
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
        }, browserMode = true)
        val controller = ApplicationController(clock.scope, store)
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1")
        try {
            clock.act { controller.refreshServerSources(); controller.job!!.join() }
            assertEquals(listOf("Living room", "Bedroom"), controller.state.value.xtreamConnections?.map { it.name })
            assertEquals(1L, controller.state.value.xtreamDefaultLive)
            assertEquals("Sync failed", controller.state.value.xtreamConnections?.last()?.let(::xtreamStatusLabel))

            clock.act {
                controller.createXtreamConnection("Garage", "https://garage.example:8080", "viewer", "fixture-password",
                    XtreamScopes(enabled = true, live = true, movies = false, series = false))
                controller.job!!.join()
            }
            assertEquals(listOf("Living room", "Bedroom", "Garage"), controller.state.value.xtreamConnections?.map { it.name })

            clock.act {
                controller.updateXtreamConnection(1, "Living room TV", XtreamScopes(enabled = true, live = true, movies = false, series = true))
                controller.job!!.join()
            }
            assertEquals("Living room TV", controller.state.value.xtreamConnections?.first()?.name)
            assertFalse(controller.state.value.xtreamConnections!!.first().scopes.movies)

            clock.act { controller.replaceXtreamPassword(2, "replacement-password"); controller.job!!.join() }
            clock.act { controller.syncXtreamConnection(2); controller.job!!.join() }
            assertEquals("queued", controller.state.value.xtreamConnections?.last()?.refresh?.state)
            clock.act { controller.setXtreamDefaultLive(2); controller.job!!.join() }
            assertEquals(2L, controller.state.value.xtreamDefaultLive)
            clock.act { controller.deleteXtreamConnection(1); controller.job!!.join() }
            assertEquals(listOf("Bedroom", "Garage"), controller.state.value.xtreamConnections?.map { it.name })
            clock.settle()

            val writes = log.filter { it.method != HttpMethod.Get }
            assertEquals(1, writes.count { it.path == "/api/iptv/connections" && it.method == HttpMethod.Post })
            assertEquals(1, writes.count { it.path == "/api/iptv/connections/1" && it.method == HttpMethod.Patch })
            assertEquals(1, writes.count { it.path == "/api/iptv/connections/1" && it.method == HttpMethod.Delete })
            assertEquals(1, writes.count { it.path == "/api/iptv/connections/2/credentials" && it.method == HttpMethod.Put })
            assertEquals(1, writes.count { it.path == "/api/iptv/connections/2/refresh" && it.method == HttpMethod.Post })
            assertEquals(1, writes.count { it.path == "/api/iptv/live-default" && it.method == HttpMethod.Put })
            assertEquals(6, writes.size, "each action sends one request: $writes")

            val created = writes.single { it.method == HttpMethod.Post && it.path == "/api/iptv/connections" }.body!!
            assertEquals(setOf("name", "url", "username", "password", "enabled", "enable_live", "enable_movies", "enable_series", "filter_adult"),
                created.keys)
            assertEquals(true, created["filter_adult"]?.jsonPrimitive?.boolean, "adult filtering is on by default")
            assertEquals("Garage", created["name"]?.jsonPrimitive?.content)
            assertEquals("https://garage.example:8080", created["url"]?.jsonPrimitive?.content)
            assertEquals("viewer", created["username"]?.jsonPrimitive?.content)
            assertEquals("fixture-password", created["password"]?.jsonPrimitive?.content)
            assertEquals(false, created["enable_movies"]?.jsonPrimitive?.boolean)
            assertEquals(false, created["enable_series"]?.jsonPrimitive?.boolean)

            val edited = writes.single { it.method == HttpMethod.Patch }.body!!
            assertEquals(setOf("name", "enabled", "enable_live", "enable_movies", "enable_series", "filter_adult"), edited.keys)
            assertEquals("Living room TV", edited["name"]?.jsonPrimitive?.content)
            assertEquals(true, edited["enable_series"]?.jsonPrimitive?.boolean)

            val renewed = writes.single { it.path == "/api/iptv/connections/2/credentials" }.body!!
            assertEquals(setOf("password"), renewed.keys, "replacing a password never resends the server address or username")
            assertEquals("replacement-password", renewed["password"]?.jsonPrimitive?.content)

            assertEquals(2, writes.single { it.path == "/api/iptv/live-default" }.body!!["catalog_id"]?.jsonPrimitive?.int)
            assertNull(writes.single { it.path == "/api/iptv/connections/2/refresh" }.body)
        } finally { controller.disconnect(); remote.close() }
    }

    @Test fun accountInfoAndAdultFilterSurviveTheListAndAConnectionCheck() = ControllerClock().use { clock ->
        val detail = """{"id":9,"name":"Premium","enabled":true,"enable_live":true,"enable_movies":true,"enable_series":true,
"credentials_encrypted":true,"filter_adult":false,"max_connections":3,
"refresh":{"state":"succeeded","error":null,"finished_at":"2026-12-01T00:00:00Z","next_at":"2026-12-08T00:00:00Z",
"counts":{"live":7300,"vod":12416,"series":1527}},
"account_info":{"status":"Active","exp_date":"1767225600","is_trial":false,"active_cons":ACTIVE,"max_connections":3,
"created_at":"2024-01-01","allowed_output_formats":["ts","m3u8"],"server_host":"provider.example","server_protocol":"https","server_timezone":"UTC","checked_at":"2026-12-10T00:00:00Z"}}"""
        val log = EngineRequests<Sent>()
        val remote = RemoteConnection("https://watch.example", store, clock.client(log) { request ->
            when (request.url.encodedPath) {
                "/api/iptv/connections" -> when (request.method) {
                    HttpMethod.Get -> json("""{"items":[${detail.replace("ACTIVE", "1")}],"next_cursor":null}""")
                    HttpMethod.Post -> json(detail.replace("ACTIVE", "0"))
                    else -> error("Unexpected connection method")
                }
                "/api/iptv/connections/9/check" -> json(detail.replace("ACTIVE", "2"))
                "/api/iptv/live-default" -> json("""{"catalog_id":9}""")
                "/api/profiles/1/source-integrations" -> json("""{"revision":1,"schemas":[],"connections":[]}""")
                "/api/profiles/1/integrations" -> json(xtreamIntegrations)
                "/api/discovery-controls" -> json(xtreamDiscoveryControls)
                "/api/bootstrap" -> json(xtreamBootstrap)
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
        }, browserMode = true)
        val controller = ApplicationController(clock.scope, store)
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1")
        try {
            clock.act { controller.refreshServerSources(); controller.job!!.join() }
            val listed = controller.state.value.xtreamConnections!!.single()
            assertFalse(listed.filterAdult, "the persisted adult filter is not forced back on")
            assertEquals(3, listed.maxConnections)
            assertEquals(7300L, listed.refresh.counts?.live)
            assertEquals(12416L, listed.refresh.counts?.vod)
            assertEquals(1527L, listed.refresh.counts?.series)
            assertEquals("Active", listed.accountInfo?.status)
            assertEquals(listOf("ts", "m3u8"), listed.accountInfo?.allowedOutputFormats)
            assertEquals("provider.example", listed.accountInfo?.serverHost)
            assertEquals(1, listed.accountInfo?.activeCons)

            clock.act { controller.checkXtreamConnection(9); controller.job!!.join() }
            assertEquals(2, controller.state.value.xtreamConnections!!.single().accountInfo?.activeCons,
                "POST /check replaces the connection's live account info")
            assertEquals("Connection info checked.", controller.state.value.xtreamNotice)
            assertEquals(1, log.count { it.path == "/api/iptv/connections/9/check" && it.method == HttpMethod.Post })

            clock.act {
                controller.createXtreamConnection("Premium 2", "https://provider.example", "viewer", "secret",
                    XtreamScopes(filterAdult = false))
                controller.job!!.join()
            }
            val posted = log.single { it.method == HttpMethod.Post && it.path == "/api/iptv/connections" }.body!!
            assertEquals(false, posted["filter_adult"]?.jsonPrimitive?.boolean, "the toggle is sent on creation")
        } finally { controller.disconnect(); remote.close() }
    }

    @Test fun aRejectedProviderLoginSaysWhatToCheck() = ControllerClock().use { clock ->
        val remote = RemoteConnection("https://watch.example", store, clock.server {
            respond("""{"error":"The IPTV provider rejected access.","error_code":"provider_credentials_rejected"}""",
                HttpStatusCode.UnprocessableEntity, headersOf(HttpHeaders.ContentType, "application/json"))
        }, browserMode = true)
        val controller = ApplicationController(clock.scope, store)
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1")
        try {
            clock.act {
                controller.createXtreamConnection("Garage", "https://garage.example", "viewer", "wrong", XtreamScopes())
                controller.job!!.join()
            }
            assertEquals("The provider rejected this login. Check the username, password and subscription.",
                controller.state.value.mutations.failure(xtreamFormTarget(null)))
            assertNull(controller.state.value.error, "the form shows the reason, so the page does not repeat it")
            assertNull(controller.state.value.xtreamConnections)
        } finally { controller.disconnect(); remote.close() }
    }

    @Test fun aFormClosesOnTheAnswerAndNotOnARefusalOrTheReloads() = ControllerClock().use { clock ->
        val log = EngineRequests<Sent>()
        var refused = true
        val remote = RemoteConnection("https://watch.example", store, clock.client(log) { request ->
            when {
                request.method != HttpMethod.Get && refused -> respond("""{"error":"Refused"}""", HttpStatusCode.UnprocessableEntity,
                    headersOf(HttpHeaders.ContentType, "application/json"))
                request.method == HttpMethod.Post -> json(xtreamCreated)
                request.method == HttpMethod.Patch || request.method == HttpMethod.Put -> json(xtreamRecord(1, "Den"))
                else -> respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }, browserMode = true)
        val controller = ApplicationController(clock.scope, store)
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1")
        val sentWhenClosed = mutableListOf<Int>()
        val close = { sentWhenClosed += log.size }
        val forms = listOf<Pair<MutationTarget, () -> Unit>>(
            xtreamFormTarget(null) to { controller.createXtreamConnection("Garage", "https://garage.example", "viewer", "fixture-password", XtreamScopes(), close) },
            xtreamFormTarget(1) to { controller.updateXtreamConnection(1, "Den", XtreamScopes(), close) },
            xtreamFormTarget(1) to { controller.replaceXtreamPassword(1, "fixture-password", close) })
        try {
            for ((target, save) in forms) {
                clock.act { save(); controller.job!!.join() }
                assertNotNull(controller.state.value.mutations.failure(target), "a refusal leaves its reason for the form")
            }
            assertTrue(sentWhenClosed.isEmpty(), "a refused form stays open")
            refused = false
            for ((_, save) in forms) {
                val before = log.size
                clock.act { save(); controller.job!!.join() }
                assertEquals(before + 1, sentWhenClosed.last(), "the form closes on its own answer, not on the reloads after it")
                clock.settle()
            }
            assertEquals(forms.size, sentWhenClosed.size, "each saved form closes once")
        } finally { controller.disconnect(); remote.close() }
    }

    @Test fun aRefusedListShowsTheServerRefusalOnce() = ControllerClock().use { clock ->
        val remote = RemoteConnection("https://watch.example", store, clock.server {
            respond("""{"error":"Use an account session.","error_code":"account_session_required"}""",
                HttpStatusCode.Forbidden, headersOf(HttpHeaders.ContentType, "application/json"))
        }, browserMode = true)
        val controller = ApplicationController(clock.scope, store)
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1")
        try {
            clock.act { controller.refreshServerSources(); controller.job!!.join() }
            assertEquals(ServerMessages.REQUEST_REFUSED, controller.state.value.xtreamConnectionsError)
            assertNull(controller.state.value.error)
            assertNull(controller.state.value.xtreamConnections)
        } finally { controller.disconnect(); remote.close() }
    }
}

private fun xtreamStatusLabel(connection: XtreamConnection): String =
    org.viptv.app.features.settings.xtreamSyncLabel(connection.refresh)
