package org.viptv.app

import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpResponseData
import io.ktor.http.content.TextContent
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveQuery

internal object LineupReviewStore : RemoteSessionStore {
    override suspend fun read(): SavedRemoteSession? = null
    override suspend fun save(session: SavedRemoteSession) = Unit
    override suspend fun clear() = Unit
}

internal const val ReviewPath = "/api/iptv/live/lineups/gaps"
internal const val Blue = """{"id":"blue_1","source":"Blue","stream":"Harbour News HD","evidence":"name","listing_now":true}"""
internal const val Green = """{"id":"green-2","source":"Green","stream":"HBR News","evidence":"alias","listing_now":false}"""
internal const val Harbour = """{"number":214,"name":"Harbour News","category":"Local","conflict":false,"choices":[$Blue,$Green]}"""
internal const val Orchard = """{"number":215,"name":"Orchard Sport","category":"Sport","conflict":true,"choices":[]}"""
internal const val Lantern = """{"number":216,"name":"Lantern","category":"Drama","conflict":false,"choices":[]}"""

internal fun gapsJson(vararg groups: String) =
    """{"lineup_id":"US_Combined","revision":"snapshot_1","gaps":[${groups.joinToString(",")}]}"""

internal class ReviewFixture : AutoCloseable {
    val clock = ControllerClock()
    val bodies = EngineRequests<Pair<String, String>>()
    val directories = EngineRequests<String>()
    var beforeDirectory: suspend () -> Unit = {}
    val lineupReads = EngineRequests<String>()
    var settings = """{"mode":"lineup","active_lineup_id":"US_Combined"}"""
    var catalog = """{"presets":[{"id":"US_Combined","name":"US Combined","country":"US","description":"Broadcast, local and cable channels","channel_count":463,"category_count":16},{"id":"Other","name":"Regional Mix","country":"US","channel_count":112,"category_count":6}],"gap_review":true}"""
    var respondToReview: suspend MockRequestHandleScope.(String) -> HttpResponseData = { respond(gapsJson(Harbour, Orchard, Lantern)) }
    val remote = RemoteConnection("https://watch.example", LineupReviewStore, clock.server { request ->
        when (val path = request.url.encodedPath) {
            "/api/iptv/live/settings" -> respond(settings)
            "/api/iptv/live/categories" -> respond("""{"items":[]}""")
            "/api/iptv/live/lineups" -> {
                lineupReads += path
                respond(catalog)
            }
            "/api/iptv/live/health-check" -> respond("{}")
            "/api/profiles/1/live/channels" -> {
                directories += request.url.encodedQuery
                beforeDirectory()
                respond("""{"connections":[{"id":"example","plugin_id":"example","account_id":"1","revision":0,"name":"Blue","enabled":true,"capabilities":["LiveTv"]}],"mode":"lineup","lineup_id":"US_Combined","channels":[],"groups":[],"complete":true,"availability":"Available"}""")
            }
            "/api/profiles/1/live/favorites" -> respond("""{"channel_ids":["unchanged"]}""")
            ReviewPath, "$ReviewPath/apply", "$ReviewPath/undo" -> {
                bodies += path to (request.body as TextContent).text
                respondToReview(path)
            }
            else -> error("Unexpected endpoint: $path")
        }
    })
    val controller = ApplicationController(clock.scope, LineupReviewStore).also {
        it.connection = remote
        it.mutable.value = ApplicationState(
            screen = Screen.Live, selectedProfile = "1", accountAccess = AccountAccess("member", false, manageIntegrations = true),
            liveQuery = LiveQuery(connection_id = "example", group_id = "local", search = "Harbour"),
            liveFavoritesOnly = true, liveFavoritesAvailable = true, liveFavorites = setOf("unchanged"),
            livePage = LivePage(emptyList(), emptyList(), listOf(
                IntegrationConnection("example", "example", "1", null, "Blue", true, 0, listOf(Capability.LIVETV))),
                complete = true, availability = Availability.AVAILABLE, mode = "lineup", lineup_id = "US_Combined"),
        )
    }

    val state get() = controller.state.value
    val review get() = checkNotNull(state.liveOrganize.review)
    fun load() = clock.act { controller.loadLiveOrganize() }
    fun send(action: ReviewAction, shown: LineupReview = review) = clock.act { controller.lineupReview(shown, action) }

    override fun close() {
        clock.close()
        remote.close()
    }
}
