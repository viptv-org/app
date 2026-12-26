package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.deviceCapability
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.Freshness
import org.viptv.app.state.Screen
import org.viptv.app.state.accept
import org.viptv.app.state.changeServer
import org.viptv.app.state.clearHistory
import org.viptv.app.state.freshen
import org.viptv.app.state.refresh
import org.viptv.app.state.returnToServer
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeBrowseAction
import org.viptv.engine.wire.HomeBrowseTarget
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.QueryValue
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@RunWith(CaseRunner::class)
internal class HomeRowsBelowTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private enum class SyncAnswer { NamesTheNextRow, SaysNothing }

    private inner class Server(var rows: List<String>, private val sync: SyncAnswer) {
        var revisions = listOf("library", "configuration", "addons", "policy", "preferences", "profiles", "home").associateWith { "1" }
        var cards = listOf("first", "second")
        var rowsBelowFail = false
        var holdRowsBelow: CompletableDeferred<Unit>? = null
        val requests = EngineRequests<String>()

        fun moves(key: String, rows: List<String> = this.rows) {
            revisions = revisions + (key to "${revisions.getValue(key)}1")
            this.rows = rows
        }

        suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData = with(scope) {
            val query = request.url.parameters
            when (val path = request.url.encodedPath) {
                "/api/v4/boot" -> { requests += "boot"; json(boot()) }
                "/api/v4/profiles/12/sync" -> sync(query)
                "/api/v4/profiles/12/home/rows" -> {
                    val offset = query["offset"]!!.toInt()
                    val limit = query["limit"]!!.toInt()
                    requests += "rows from $offset"
                    val answer = buildJsonObject {
                        put("rows", listed(offset, limit)); put("origins", JsonArray(emptyList()))
                        put("next_offset", next(offset + limit)); put("total_rows", rows.size); put("complete", true)
                        put("revisions", revisionsJson())
                    }
                    holdRowsBelow?.await()
                    if (rowsBelowFail) json(JsonObject(emptyMap()), HttpStatusCode.ServiceUnavailable) else json(answer)
                }
                "/api/profiles/12/history" -> json(JsonObject(emptyMap()))
                else -> { requests += path; json(JsonObject(emptyMap()), HttpStatusCode.NotFound) }
            }
        }

        private fun boot() = buildJsonObject {
            put("contract_version", 4)
            put("identity", buildJsonObject {
                put("profiles", buildJsonArray { add(buildJsonObject { put("id", "12"); put("name", "Preview") }) })
                put("profile_id", "12")
            })
            put("revisions", revisionsJson()); put("origins", JsonArray(emptyList())); put("saved_ids", JsonArray(emptyList()))
            put("home_shell", shell(BOOT_ROWS, namesNextRow = true))
        }

        private fun MockRequestHandleScope.sync(known: Parameters): HttpResponseData {
            val moved = revisions.filter { (key, value) -> known[key] != value }.keys
            requests += "sync"
            if (moved.isEmpty()) return respond("", HttpStatusCode.NoContent)
            return json(buildJsonObject {
                put("revisions", revisionsJson()); put("origins", JsonArray(emptyList()))
                if (moved == setOf("library")) { put("continue_cards", JsonArray(emptyList())); put("favorites_cards", JsonArray(emptyList())) }
                else { put("home_shell", shell(SYNC_ROWS, sync == SyncAnswer.NamesTheNextRow)); put("saved_ids", JsonArray(emptyList())) }
            })
        }

        private fun shell(count: Int, namesNextRow: Boolean) = buildJsonObject {
            put("scope", Json.encodeToJsonElement(Scope("server", "owner", "12", 1))); put("revision", 1); put("complete", true)
            put("featured", JsonArray(emptyList())); put("rows", listed(0, count))
            if (namesNextRow) put("next_row_offset", next(count))
        }

        private fun next(offset: Int) = JsonPrimitive(offset.takeIf { it < rows.size })
        private fun listed(offset: Int, limit: Int) = Json.encodeToJsonElement(rows.drop(offset).take(limit).map(::row))
        private fun row(id: String) = HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.DISCOVER, listOf(
            QueryValue("type", listOf("movie")), QueryValue("catalog", listOf(id)))), id = id, title = id, provider_id = "addon:1",
            state = RowState.READY, cards = cards.map { Card(MediaIdentity("$id-$it", "movie", emptyList()), provider_id = "addon:1", title = "$id $it", badges = emptyList()) })
        private fun revisionsJson() = JsonObject(revisions.mapValues { JsonPrimitive(it.value) })
        private fun MockRequestHandleScope.json(body: JsonObject, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(body.toString(), status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private inner class Viewer(private val clock: ControllerClock, val server: Server) {
        private val time = TestTimeSource()
        private val remote = RemoteConnection("https://watch.example", NoSession, clock.server { server.answer(this, it) }, browserMode = false, preferV4 = true)
        val controller = ApplicationController(clock.scope, NoSession, freshness = Freshness(time))
            .also { it.capability = { clock.away { deviceCapability() } } }
        val state get() = controller.state.value
        val shown get() = state.home?.rows.orEmpty().map { it.id }.filter { it.startsWith("row") }
        private val seen = mutableListOf<List<String>>()

        fun starts() {
            val boot = clock.act { remote.bootstrap() }
            controller.connection = remote
            clock.act { controller.accept(boot) }
            clock.settle()
            clock.scope.launch { controller.state.collect { if (seen.lastOrNull() != shown) seen += shown } }
            clock.settle()
            forgets()
        }
        fun forgets() { seen.clear(); seen += shown; server.requests.clear() }
        fun homes() = seen.toList()
        fun does(action: ApplicationController.() -> Unit) = clock.act { controller.action() }
        fun checks() { time += 3.seconds; does { freshen() } }
        fun titles(row: String) = state.home!!.rows.single { it.id == row }.cards.map { it.title }
    }

    private class OnScreen(controller: ApplicationController, private val surface: TestSurface) : AutoCloseable {
        private var frame = 0L
        private var focusManager: FocusManager? = null
        private val scene = uiScene(surface.widthDp, surface.heightDp) {
            focusManager = LocalFocusManager.current
            App(television = surface.television, browser = surface.browser, desktopChrome = surface.desktop,
                providedController = controller, manageControllerLifecycle = false)
        }

        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        private fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")
        private fun find(title: String) = nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && label(it).contains(title) }
        fun focused() = nodes().lastOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label).orEmpty()
        fun frames(count: Int = 40) = repeat(count) { scene.renderFrame(frame++ * 16_666_667L) }
        fun place(title: String) = find(title)?.boundsInRoot?.let { it.left.toInt() to it.top.toInt() }

        private fun down() {
            if (!surface.television) {
                nodes().filter { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) && it.config.contains(SemanticsActions.ScrollBy) }
                    .maxBy { it.boundsInRoot.width * it.boundsInRoot.height }.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 200f)
                return
            }
            val consumed = scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp))
            if (!consumed) requireNotNull(focusManager).moveFocus(FocusDirection.Down)
        }

        fun reaches(title: String) {
            frames()
            repeat(30) {
                if (if (surface.television) title in focused() else find(title) != null) return
                down()
                frames()
            }
            error("$title is out of reach on $surface: focus ${focused()}, shown ${nodes().map(::label).filter(String::isNotBlank)}")
        }

        override fun close() = scene.close()
    }

    private fun rows(count: Int) = (1..count).map { "row$it" }

    private fun viewer(count: Int = 8, sync: SyncAnswer = SyncAnswer.NamesTheNextRow, test: Viewer.() -> Unit) =
        ControllerClock().use { clock -> Viewer(clock, Server(rows(count), sync)).apply { starts() }.test() }

    private fun onEverySync(count: Int = 8, test: Viewer.(SyncAnswer) -> Unit) =
        SyncAnswer.entries.forEach { sync -> viewer(count, sync) { test(sync) } }

    @Test fun everyRowIsStillOnHomeAfterASettingChangedElsewhere() = onEverySync { sync ->
        assertEquals(rows(8), shown, "every row is there after the start")
        server.moves("configuration")
        checks()
        assertEquals(rows(8), shown, "$sync")
        assertEquals(listOf(rows(8)), homes(), "no row leaves and comes back, $sync")
    }

    @Test fun aHomeLongerThanOneAnswerIsReadToItsEnd() = onEverySync(count = 23) { sync ->
        assertEquals(rows(23), shown, "the start reads every row")
        server.moves("addons")
        checks()
        assertEquals(rows(23), shown, "$sync")
        assertEquals(listOf(rows(23)), homes(), "$sync")
    }

    @Test fun aHomeWithoutMoreRowsAsksForNone() = viewer(count = 6) {
        server.moves("configuration")
        checks()
        assertEquals(rows(6), shown)
        assertEquals(listOf("sync"), server.requests.filter { it == "sync" || it.startsWith("rows") })
    }

    @Test fun theRowsOnScreenStayUntilAllNewOnesAreRead() = onEverySync { sync ->
        server.moves("configuration", rows = rows(9) - "row7")
        server.cards = listOf("third")
        server.holdRowsBelow = CompletableDeferred()
        checks()
        assertEquals(rows(8), shown, "$sync")
        assertEquals(listOf("row1 first", "row1 second"), titles("row1"), "$sync")

        server.holdRowsBelow!!.complete(Unit)
        does { }
        assertEquals(rows(9) - "row7", shown, "$sync")
        assertEquals(listOf("row1 third"), titles("row1"), "$sync")
        assertEquals(listOf("row8 third"), titles("row8"), "$sync")
        assertEquals(listOf(rows(8), rows(9) - "row7"), homes(), "one Home replaces the other, $sync")
    }

    private val surfaces = listOf(Surfaces.tv, Surfaces.phone, Surfaces.desktop1280)

    @Test @Each("surfaces") fun thePageStaysWhereItIsWhileHomeIsReadAgain(surface: TestSurface) {
        onEverySync { sync ->
            OnScreen(controller, surface).use { screen ->
                screen.reaches("row7 first")
                val place = assertNotNull(screen.place("row7 first"))
                fun stays(moment: String) {
                    screen.frames()
                    assertEquals(place, screen.place("row7 first"), "$surface, $sync: the page moved $moment")
                    if (surface.television) assertTrue("row7 first" in screen.focused(), "$surface, $sync: focus is on ${screen.focused()} $moment")
                }
                server.moves("configuration", rows = rows(9))
                server.holdRowsBelow = CompletableDeferred()
                checks()
                stays("while the rows below are read")
                server.holdRowsBelow!!.complete(Unit)
                does { }
                assertEquals(rows(9), shown, "$surface, $sync")
                stays("when they arrived")
            }
        }
    }

    @Test fun rowsThatFailedToLoadAreReadAgainAtTheNextCheck() = onEverySync { sync ->
        server.moves("configuration")
        server.rowsBelowFail = true
        checks()
        assertEquals(rows(6), shown.take(6), "$sync")

        server.rowsBelowFail = false
        checks()
        assertEquals(rows(8), shown, "$sync")
        forgets()
        checks()
        assertEquals(listOf("sync"), server.requests.toList(), "nothing is left to read, $sync")
    }

    @Test fun aFailedReadKeepsTheRowsBelowWhenNoTitleMoved() = viewer {
        server.moves("profiles")
        server.rowsBelowFail = true
        does { refresh() }
        assertEquals(rows(8), shown, "the same rows are still the server's")
    }

    @Test fun rowsMissedAtTheStartComeWithTheNextCheck() = ControllerClock().use { clock ->
        with(Viewer(clock, Server(rows(8), SyncAnswer.NamesTheNextRow))) {
            server.rowsBelowFail = true
            starts()
            assertEquals(rows(BOOT_ROWS), shown)
            server.rowsBelowFail = false
            checks()
            assertEquals(rows(8), shown)
        }
    }

    @Test fun rowsStillLoadingAtChangeServerAreThereOnTheWayBack() = ControllerClock().use { clock ->
        with(Viewer(clock, Server(rows(8), SyncAnswer.NamesTheNextRow))) {
            server.holdRowsBelow = CompletableDeferred()
            starts()
            assertEquals(rows(BOOT_ROWS), shown)
            does { changeServer() }
            server.holdRowsBelow!!.complete(Unit)
            does { }
            does { returnToServer() }
            assertEquals(rows(8), shown)
        }
    }

    @Test fun anActionThatReadsHomeAgainKeepsEveryRow() {
        val actions = mapOf<String, ApplicationController.() -> Unit>("a refresh" to { refresh() }, "clearing the history" to { clearHistory() })
        for ((name, action) in actions) viewer(count = 15) {
            does(action)
            assertTrue("boot" in server.requests, "$name reads Home again")
            assertEquals(rows(15), shown, name)
            assertEquals(listOf(rows(15)), homes(), name)
            assertEquals(Screen.Home, state.screen)
        }
    }

    private companion object {
        const val BOOT_ROWS = 4
        const val SYNC_ROWS = 6
    }
}
