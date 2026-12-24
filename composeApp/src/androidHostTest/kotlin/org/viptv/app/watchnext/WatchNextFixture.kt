package org.viptv.app.watchnext

import android.content.Intent
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.viptv.app.EngineRequests
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.ParentAccess
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProfileCapabilities
import org.viptv.app.connection.ProfileManagement
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.ServerProfile
import org.viptv.app.connection.configureTransport
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.updateState
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.ContinuationEntry
import org.viptv.engine.wire.ContinuationPage
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.HomeBrowseAction
import org.viptv.engine.wire.HomeBrowseTarget
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.PlaybackRecord
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import java.util.concurrent.ConcurrentHashMap

internal const val WATCHED_AT = 1_700_000_000_000L

internal fun movie(name: String, progress: Double = 0.5) = Card(MediaIdentity("id-$name", "movie", emptyList()),
    metadata = CardMetadata(runtime_minutes = 100), provider_id = "addon:1", title = name, progress = progress, badges = emptyList(),
    landscape = "https://image.tmdb.org/t/p/original/$name.jpg", poster = "https://image.tmdb.org/t/p/original/$name-poster.jpg")

internal fun episode(show: String, number: Long, progress: Double? = null) = Card(
    MediaIdentity("id-$show:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)), provider_id = "addon:1",
    title = show, subtitle = "S1 E$number", progress = progress, badges = emptyList(),
    parent_identity = MediaIdentity("id-$show", "series", emptyList()))

internal fun entry(card: Card, watched: Long, status: ContinuationStatus = if (card.progress == null) ContinuationStatus.NEXT else ContinuationStatus.RESUME) =
    ContinuationEntry(card, PlaybackRecord(identity = card.identity, provider_id = card.provider_id, title = card.title,
        position_millis = ((card.progress ?: 0.0) * 6_000_000).toLong(), duration_millis = 6_000_000, updated_at_millis = WATCHED_AT + watched), status)

internal class WatchNextFixture : AutoCloseable {
    val provider: FakeTvProvider = Robolectric.setupContentProvider(FakeTvProvider::class.java, "android.media.tv")
    @Volatile var time = WATCHED_AT + 1_000_000
    val jobs = WatchNextJobs(RuntimeEnvironment.getApplication()) { time }
    val shelf = WatchNextShelf(RuntimeEnvironment.getApplication(), { time }, jobs::follow) { id ->
        Intent(AndroidWatchNext.ACTION_OPEN).setClassName(RuntimeEnvironment.getApplication(), "org.viptv.experiment.MainActivity").putExtra("id", id)
    }
    val lists = ConcurrentHashMap<String, List<ContinuationEntry>>()
    val reads = EngineRequests<String>()
    val answers = Channel<Unit>(Channel.UNLIMITED)
    @Volatile var held = false
    @Volatile var down = false
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val client = HttpClient(MockEngine { request ->
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val profile = Regex("/api/profiles/([^/]+)/continue").matchEntire(request.url.encodedPath)?.groupValues?.get(1)
            ?: return@MockEngine respond("{}", HttpStatusCode.OK, json)
        reads += profile
        if (held) answers.receive()
        if (down) return@MockEngine respond("""{"error":"down"}""", HttpStatusCode.BadGateway, json)
        respond(Json.encodeToString(ContinuationPage(scopeOf(profile), 1, lists[profile].orEmpty(), null, true)), HttpStatusCode.OK, json)
    }) { configureTransport() }
    val controller = ApplicationController(scope, store)

    fun scopeOf(profile: String, account: String = "account") = Scope("viptv:remote", account, profile, 1)

    fun connect(server: String = "https://watch.example") {
        controller.connection = RemoteConnection(server, store, client, browserMode = false)
    }

    fun signedIn(profile: String = "1", kids: Boolean = false, restricted: Boolean = kids, locked: Boolean = false, account: String = "account",
        management: Boolean = true) = ApplicationState(screen = Screen.Home, selectedProfile = profile,
        profiles = listOf("1", "2", "3").map { Profile(it, "Profile $it", null, locked = locked && it == profile) },
        profileManagement = if (management) managed(profile, kids, restricted, locked) else null, home = home(profile, account))

    private fun managed(profile: String, kids: Boolean, restricted: Boolean, locked: Boolean): ProfileManagement {
        val open = FeatureAvailability("Available")
        return ProfileManagement(listOf("1", "2", "3").map { ServerProfile(it, "Profile $it", kids = kids && it == profile, locked = locked && it == profile) },
            ProfileCapabilities(open, open, open, open, open, open), ParentAccess(restricted, false, restricted))
    }

    fun home(profile: String, account: String = "account") = HomeSnapshot(scopeOf(profile, account), 1,
        rows = listOf(HomeRow(HomeBrowseAction(HomeBrowseTarget.CONTINUE), "continue", "Continue Watching", provider_id = "library",
            state = RowState.READY, cards = lists[profile].orEmpty().map { it.card })), complete = true)

    fun follow() = scope.launch { WatchNextPublisher(controller, shelf, settleMillis = 20, retryDelays = listOf(20)).follow() }

    fun lists(profile: String, vararg entries: ContinuationEntry) { lists[profile] = entries.toList() }

    /** The server's list changed and the app's Home row followed. */
    fun changed(profile: String, vararg entries: ContinuationEntry) {
        lists(profile, *entries)
        controller.updateState { it.copy(home = home(profile)) }
    }

    fun show(state: ApplicationState) { controller.mutable.value = state }

    override fun close() { scope.cancel(); controller.connection?.close() }
}
