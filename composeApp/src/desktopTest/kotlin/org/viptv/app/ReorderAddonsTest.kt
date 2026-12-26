package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.settings.AddonFilter
import org.viptv.app.features.settings.AddonProvides
import org.viptv.app.features.settings.addonOrderAfterMove
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class ReorderAddonsTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun addon(n: Int, plugin: String = "stremio", capabilities: List<Capability> = listOf(Capability.DISCOVERY)) =
        IntegrationConnection("${if (plugin == "stremio") "addon" else plugin}:$n", plugin, "7", null, "Addon $n", true, 3, capabilities)

    private fun integrationsJson(vararg installed: Int) = """{"configuration":{"scope":{"connection_id":"server","account_id":"7","profile_id":"12","revision":9},""" +
        """"mode":"Server","name":"Parent","browsing_plugin":"stremio","assignments":[""" +
        installed.joinToString(",") { """{"connection_id":"addon:$it","enabled":["Discovery"]}""" } + """]},"connections":[""" +
        installed.joinToString(",") { """{"id":"addon:$it","plugin_id":"stremio","account_id":"7","name":"Addon $it","enabled":true,"revision":3,"capabilities":["Discovery"]}""" } + "]}"

    private fun addonsJson(order: List<Int>, priority: Boolean = true) = """{"items":[""" +
        order.withIndex().joinToString(",") { (index, id) -> """{"id":$id,"name":"Addon $id","enabled":true${if (priority) ""","priority":$index""" else ""}}""" } +
        """],"next_cursor":null}"""

    private fun bootstrap() = buildJsonObject {
        put("identity", buildJsonObject {
            put("profiles", buildJsonArray { add(buildJsonObject { put("id", "12"); put("name", "Parent") }) })
            put("profile_id", "12")
        })
        put("home", Json.encodeToJsonElement(HomeSnapshot(Scope("server", "owner", "12", 1), 1, rows = emptyList(), complete = true)))
        put("integrations", JsonArray(emptyList()))
    }.toString()

    private class OrderServer(var order: List<Int>, val fail: Boolean = false, val gate: CompletableDeferred<Unit>? = null) {
        val saves = EngineRequests<List<Int>>()
        val started = CompletableDeferred<Unit>()
    }

    private fun CoroutineScope.controller(server: OrderServer): ApplicationController {
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            val body = when {
                path == "/api/addons/order" -> {
                    assertEquals(HttpMethod.Put, request.method)
                    val ids = Json.parseToJsonElement((request.body as TextContent).text).jsonObject.getValue("addon_ids").jsonArray.map { it.jsonPrimitive.int }
                    server.saves += ids
                    server.started.complete(Unit)
                    server.gate?.await()
                    if (server.fail) return@MockEngine respond("""{"error":"storage"}""", HttpStatusCode.InternalServerError, headersOf(HttpHeaders.ContentType, "application/json"))
                    server.order = ids
                    addonsJson(ids)
                }
                path == "/api/addons" -> addonsJson(server.order)
                path == "/api/profiles/12/integrations" -> integrationsJson(*server.order.toIntArray())
                path == "/api/bootstrap" -> bootstrap()
                else -> return@MockEngine respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val controller = ApplicationController(this, store)
        controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "12",
            addons = server.order.map { addon(it) }, addonsLoaded = true, addonsReorderable = true)
        return controller
    }

    private suspend fun ApplicationController.settleOrder() {
        awaitState(what = "the addon order save to finish") { !state.value.mutations.isPending(ADDON_ORDER_TARGET) }
    }

    @Test fun aMoveShowsInTheSameFrameAndSavesTheWholeList() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val server = OrderServer(listOf(1, 2, 3), gate = gate)
        val controller = controller(server)
        try {
            controller.reorderAddons(listOf("addon:2", "addon:1", "addon:3"))
            assertEquals(listOf("addon:2", "addon:1", "addon:3"), controller.state.value.addons.map { it.id })
            assertTrue(controller.state.value.mutations.isPending(ADDON_ORDER_TARGET))
            gate.complete(Unit)
            controller.settleOrder()
            assertEquals(listOf(listOf(2, 1, 3)), server.saves.toList())
            assertEquals(listOf("addon:2", "addon:1", "addon:3"), controller.state.value.addons.map { it.id })
            assertNull(controller.state.value.mutations.failure(ADDON_ORDER_TARGET))
        } finally { controller.connection?.close() }
    }

    @Test fun movesMadeWhileASaveRunsAreSavedNextAndNotLost() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val server = OrderServer(listOf(1, 2, 3), gate = gate)
        val controller = controller(server)
        try {
            controller.reorderAddons(listOf("addon:1", "addon:3", "addon:2"))
            server.started.await()
            controller.reorderAddons(listOf("addon:3", "addon:1", "addon:2"))
            assertEquals(listOf("addon:3", "addon:1", "addon:2"), controller.state.value.addons.map { it.id })
            gate.complete(Unit)
            controller.settleOrder()
            assertEquals(listOf(listOf(1, 3, 2), listOf(3, 1, 2)), server.saves.toList())
            assertEquals(listOf("addon:3", "addon:1", "addon:2"), controller.state.value.addons.map { it.id })
        } finally { controller.connection?.close() }
    }

    @Test fun aFailedSaveRollsBackAndLeavesARetryableMessage() = runBlocking<Unit> {
        val server = OrderServer(listOf(1, 2, 3), fail = true)
        val controller = controller(server)
        try {
            controller.reorderAddons(listOf("addon:3", "addon:1", "addon:2"))
            assertEquals(listOf("addon:3", "addon:1", "addon:2"), controller.state.value.addons.map { it.id })
            controller.settleOrder()
            assertEquals(listOf("addon:1", "addon:2", "addon:3"), controller.state.value.addons.map { it.id })
            assertEquals("$ADDON_ORDER_FAILURE Try again.", controller.state.value.mutations.failure(ADDON_ORDER_TARGET))
        } finally { controller.connection?.close() }
    }

    @Test fun anOlderServerWithoutPrioritiesIsNotReorderable() = runBlocking<Unit> {
        val client = HttpClient(MockEngine { request ->
            respond(if (request.url.encodedPath == "/api/addons") addonsJson(listOf(1, 2), priority = false) else integrationsJson(1, 2),
                headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        try {
            assertFalse(remote.addons("12").reorderable)
        } finally { remote.close() }
        val prioritized = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
            respond(if (request.url.encodedPath == "/api/addons") addonsJson(listOf(2, 1)) else integrationsJson(1, 2),
                headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }, browserMode = false)
        try {
            val inventory = prioritized.addons("12")
            assertTrue(inventory.reorderable)
            assertEquals(listOf("addon:2", "addon:1"), inventory.addons.map { it.id })
        } finally { prioritized.close() }
    }

    @Test fun aReadOnlySessionIgnoresReorder() = runBlocking<Unit> {
        val server = OrderServer(listOf(1, 2))
        val controller = controller(server)
        controller.mutable.value = controller.mutable.value.copy(addonsReorderable = false)
        try {
            controller.reorderAddons(listOf("addon:2", "addon:1"))
            assertEquals(listOf("addon:1", "addon:2"), controller.state.value.addons.map { it.id })
            assertTrue(server.saves.toList().isEmpty())
        } finally { controller.connection?.close() }
    }

    @Test fun localOrderKeepsPrivateSourcesInTheirSlots() {
        val installed = listOf(addon(1), addon(9, "vsources"), addon(2), addon(8, "xtream"), addon(3))
        assertEquals(listOf("addon:3", "vsources:9", "addon:1", "xtream:8", "addon:2"),
            withAddonOrder(installed, listOf("addon:3", "addon:1", "addon:2")))
        assertFailsWith<LocalFailure> { withAddonOrder(installed, listOf("addon:3", "addon:1")) }
    }

    @Test fun movesStopAtTheEndsAndFilteredMovesLeaveHiddenAddonsInPlace() {
        val all = listOf(addon(1), addon(2, capabilities = listOf(Capability.SOURCES)), addon(3), addon(4))
        assertNull(addonOrderAfterMove(all, all, "addon:1", -1))
        assertNull(addonOrderAfterMove(all, all, "addon:4", 1))
        assertEquals(listOf("addon:2", "addon:1", "addon:3", "addon:4"), addonOrderAfterMove(all, all, "addon:2", -1))
        val shown = AddonFilter(provides = AddonProvides.CATALOGS).filtered(all)
        assertEquals(listOf("addon:1", "addon:3", "addon:4"), shown.map { it.id })
        assertEquals(listOf("addon:3", "addon:2", "addon:1", "addon:4"), addonOrderAfterMove(all, shown, "addon:3", -1))
        assertNull(addonOrderAfterMove(all, shown, "addon:2", -1))
    }
}
