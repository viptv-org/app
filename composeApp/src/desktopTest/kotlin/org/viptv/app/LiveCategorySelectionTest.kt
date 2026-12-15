package org.viptv.app

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.live.LiveRoute
import org.viptv.app.images.ConfigureImageLoading
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class LiveCategorySelectionTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private data class Row(val id: String, val source: String, val category: String, val label: String)
    private val rows = listOf(
        Row("espn", "iptv:17", "6", "USA SPORTS"),
        Row("fs1", "iptv:17", "6", "USA SPORTS"),
        Row("cnn", "iptv:17", "2", "USA NEWS"),
        Row("hbo", "iptv:6", "9", "USA MOVIES"),
    )
    private val allConnections = listOf("iptv:17" to "Alpha IPTV", "iptv:6" to "Beta IPTV").map { (id, name) ->
        IntegrationConnection(id, "iptv", "1", "1", name, true, 1, listOf(Capability.LIVETV))
    }

    private fun channel(row: Row, scoped: Boolean) = LiveChannel(
        id = row.id, connection_id = row.source,
        card = Card(MediaIdentity(row.id, "live", emptyList()), provider_id = row.source, title = row.id.uppercase(), badges = emptyList()),
        group_id = if (scoped) "${row.source}::${row.category}" else row.category, group_name = row.label,
    )

    private fun page(connections: List<IntegrationConnection>, connection: String?, group: String?): LivePage {
        val scoped = connection == null && connections.size > 1
        val served = rows.filter { row -> connections.any { it.id == row.source } && (connection == null || row.source == connection) }
        val groups = served.distinctBy { it.source to it.category }
            .map { LiveGroup(id = if (scoped) "${it.source}::${it.category}" else it.category, label = it.label) }
        val channels = served.map { channel(it, scoped) }.filter { channel -> group == null || channel.group_id == group }
        return LivePage(channels = channels, groups = groups, connections = connections, complete = true, availability = Availability.AVAILABLE)
    }

    private inner class Fixture(val connections: List<IntegrationConnection> = allConnections) {
        val queries = EngineRequests<Parameters>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private fun MockRequestHandleScope.json(body: String) =
            respond(ByteReadChannel(body), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        private val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            when {
                path.endsWith("/live/channels") -> {
                    queries += request.url.parameters
                    json(Json.encodeToString(page(connections, request.url.parameters["connection_id"], request.url.parameters["group_id"])))
                }
                path.endsWith("/favorites") -> json("""{"channel_ids":[]}""")
                path.endsWith("/guides") -> json("""{"guides":[]}""")
                path.endsWith("/guide") -> json("""{"channel_id":"${path.split('/').dropLast(1).last()}","programs":[],"availability":"Unsupported"}""")
                else -> json("{}")
            }
        }) { configureTransport() }
        val controller = ApplicationController(scope, store).also {
            it.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
            it.mutable.value = ApplicationState(screen = Screen.Live, selectedProfile = "1", accountAccess = AccountAccess("owner", true), livePage = page(connections, null, null))
        }
        fun settle() = runBlocking { withTimeout(5.seconds) { controller.job?.join() } }
        fun close() { scope.cancel(); client.close() }
    }

    private fun scene(surface: TestSurface, controller: ApplicationController) = surface.scene(deterministicImages) {
        surface.Themed {
            ConfigureImageLoading()
            val state by controller.state.collectAsState()
            LiveRoute(state, controller, surface.television)
        }
    }

    @Test fun aSourceScopedCategoryKeepsAllSourcesAndSurvivesEveryReload() {
        val f = Fixture()
        try {
            f.controller.filterLive("iptv:17::6"); f.settle()
            val first = f.queries.last()
            assertEquals("iptv:17::6", first["group_id"])
            assertNull(first["connection_id"])
            assertEquals(listOf("espn", "fs1"), f.controller.state.value.livePage?.channels?.map { it.id })
            assertNull(f.controller.state.value.liveQuery.connection_id, "a category served by one provider must not pin that provider")
            f.controller.refreshLive(); f.settle()
            assertNull(f.queries.last()["connection_id"], "the reload stays on All sources")
            assertEquals(listOf("espn", "fs1"), f.controller.state.value.livePage?.channels?.map { it.id })
        } finally { f.close() }
    }

    @Test fun anEmptySingleSourcePageDoesNotPinAProviderTheUserNeverChose() {
        val f = Fixture(allConnections.take(1))
        try {
            f.controller.filterLive("missing"); f.settle()
            assertEquals(emptyList(), f.controller.state.value.livePage?.channels)
            assertNull(f.controller.state.value.liveQuery.connection_id)
            assertEquals("missing", f.controller.state.value.liveQuery.group_id)
        } finally { f.close() }
    }

    @Test fun everyLayoutKeepsTheChosenCategoryAndItsChannels() {
        for (surface in listOf(Surfaces.tv, Surfaces.phone, Surfaces.desktop1280, Surfaces.desktop1440)) {
            val television = surface.television
            val name = surface.name
            val f = Fixture()
            val scene = scene(surface, f.controller)
            try {
                scene.renderUntil(what = "$name: the guide") { texts(scene).any { it.contains("ESPN") } }
                if (television) {
                    assertTrue(control(scene, "Group: All").config[SemanticsActions.OnClick].action!!.invoke())
                    scene.renderUntil(what = "$name: the Group list") { texts(scene).any { it.startsWith("USA SPORTS") } }
                    assertTrue(nodes(scene).first { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton && text(it).startsWith("USA SPORTS") }
                        .config[SemanticsActions.OnClick].action!!.invoke())
                } else f.controller.filterLive("iptv:17::6")
                scene.renderUntil(what = "$name: the category's channels") {
                    f.controller.state.value.liveQuery.group_id == "iptv:17::6" && !texts(scene).any { it.contains("CNN") }
                }
                f.controller.refreshLive()
                scene.renderUntil(what = "$name: the reload") { texts(scene).any { it.contains("ESPN") } }
                val texts = texts(scene)
                assertFalse(texts.any { it.startsWith("No channels here yet") }, "$name: the category is not empty: $texts")
                assertTrue(texts.any { it.contains("FS1") }, "$name: both channels show: $texts")
                assertTrue(texts.any { if (surface == Surfaces.phone) it.contains("USA SPORTS") else it == "Group: USA SPORTS" }, "$name: the group filter names the category: $texts")
                capture(scene, "live-category-$name")
            } finally { scene.close(); f.close() }
        }
    }

    private fun control(scene: ImageComposeScene, label: String) =
        nodes(scene).single { it.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList && text(it) == label }
    private fun texts(scene: ImageComposeScene) = nodes(scene).map(::text).filter(String::isNotBlank)
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun capture(scene: ImageComposeScene, name: String) {
        val directory = System.getenv("VIPTV_LIVE_CAPTURE_DIR") ?: return
        File(directory).mkdirs()
        scene.render(1_000_000_000L).use { image -> image.encodeToData()!!.use { File(directory, "$name.png").writeBytes(it.bytes) } }
    }
}
