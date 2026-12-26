package org.viptv.app

import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import org.junit.Rule
import org.viptv.app.cast.*
import org.viptv.app.components.PENDING_PLAYBACK_LABEL
import org.viptv.app.connection.*
import org.viptv.app.downloads.*
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.io.File
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class, InternalComposeUiApi::class)
class FinishedContinueCardTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class Surface(val width: Int, val height: Int, val screen: Screen = Screen.Home, val television: Boolean = false,
        val desktop: Boolean = false, val segment: String? = null) {
        PhoneHome(390, 844),
        TabletHome(834, 1194),
        DesktopHome(1280, 900, desktop = true),
        TvHome(1920, 1080, television = true),
        PhonePage(390, 844, Screen.ContinueWatching),
        DesktopPage(1280, 900, Screen.ContinueWatching, desktop = true),
        TvPage(1920, 1080, Screen.ContinueWatching, television = true),
        PhoneLibrary(390, 844, Screen.Library, segment = "Continue watching"),
        TvLibrary(1920, 1080, Screen.Library, television = true, segment = "Continue watching"),
    }

    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class MemoryFiles : DownloadFiles {
        private val stored = mutableMapOf<String, ByteArray>()
        private var book: String? = null
        override fun size(name: String) = stored[name]?.size?.toLong() ?: 0L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = Unit
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) { stored[name] = bytes }
        override fun read(name: String): ByteArray? = stored[name]
        override fun delete(name: String) { stored.remove(name) }
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 100L * FakeDownloads.GIB
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
    }

    private class Reply(val status: ContinuationStatus = ContinuationStatus.UNAVAILABLE, val item: Card? = null,
        val http: HttpStatusCode = HttpStatusCode.OK, val held: CompletableDeferred<Unit>? = null)

    private class ConnectedTelevision : CastSender {
        override val link = MutableStateFlow<CastLink>(CastLink.Connected(CastDevice("Living Room TV")))
        override val events = MutableSharedFlow<CastEvent>(extraBufferCapacity = 16)
        override fun choose() = Unit
        override suspend fun load(load: CastLoad) = Unit
        override fun send(message: JsonObject) = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun seek(positionMillis: Long) = Unit
        override fun volume(level: Float) = Unit
        override fun mute(muted: Boolean) = Unit
        override fun tracks(active: List<Long>) = Unit
        override fun unload() = Unit
        override fun end() = Unit
        override fun leave() = Unit
        override fun reconnect() = Unit
    }

    private inner class Shell(val surface: Surface, val finished: Card = watched, downloaded: List<Card>? = null,
        unsent: List<OfflineProgress> = emptyList(), private val announced: NextEpisode? = null,
        private val answer: (String) -> Reply = { Reply(ContinuationStatus.NEXT, second) }) : AutoCloseable {
        val clock = ControllerClock()
        val asked = EngineRequests<String>()
        val searched = EngineRequests<String>()
        private val entry = ContinuationEntry(finished, PlaybackRecord(identity = finished.identity, provider_id = finished.provider_id,
            title = finished.title, position_millis = 1_400_000, duration_millis = 1_420_000, updated_at_millis = 1_000,
            completed_at_millis = 1_000, parent_identity = finished.parent_identity, metadata_origin = finished.metadata_origin),
            ContinuationStatus.CAUGHTUP, next_episode = announced)
        private val page = Json.encodeToString(ContinuationPage(home, 1, listOf(entry), complete = true))
        private val bootstrap = Json.encodeToString(buildJsonObject {
            put("contract_version", 3)
            putJsonObject("identity") {
                put("account_id", "1"); put("profile_id", "1")
                putJsonArray("profiles") { add(buildJsonObject { put("id", "1"); put("name", "Viewer") }) }
            }
            put("home", Json.encodeToJsonElement(HomeSnapshot(home, 1, rows = listOf(HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE),
                id = CONTINUE_ROW, title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = listOf(finished))), complete = true)))
            put("continuation", Json.encodeToJsonElement(ContinuationPage(home, 1, listOf(entry), complete = true)))
            put("library", buildJsonObject { put("cards", JsonArray(emptyList())); put("complete", true) })
            put("preferences", buildJsonObject {})
        })

        private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))

        private var unreachable = false
        var searchHeld: CompletableDeferred<Unit>? = null
        private var titleHeld: CompletableDeferred<Unit>? = null
        private val titleAsked = EngineRequests<String>()
        private val client = clock.server { request ->
            if (unreachable) throw java.io.IOException("unreachable")
            val body by lazy { Json.parseToJsonElement((request.body as TextContent).text).jsonObject }
            when (val path = request.url.encodedPath) {
                "/api/bootstrap" -> json(bootstrap)
                "/api/profiles/1/continue" -> json(page)
                "/api/profiles/1/continue/next" -> {
                    asked += body.getValue("identity").jsonObject.getValue("id").jsonPrimitive.content
                    val answer = answer(body.getValue("identity").jsonObject.getValue("id").jsonPrimitive.content)
                    answer.held?.await()
                    if (answer.http == HttpStatusCode.OK) json(Json.encodeToString(NextEpisodeResult(answer.status, answer.item)))
                    else json("""{"error":"Not available"}""", answer.http)
                }
                "/api/meta/series/${series.identity.id}" -> {
                    titleAsked += path
                    titleHeld?.await()
                    json(Json.encodeToString(DetailSnapshot(series,
                        episodes = listOf(first.copy(badges = listOf("Watched")), second, third), next_cursor = null, seasons = listOf(EpisodeSeason(1, 3, 0)))))
                }
                "/api/streams" -> { searched += body["id"]?.jsonPrimitive?.content.orEmpty(); searchHeld?.await(); json("""{"id":"job-1"}""") }
                "/api/profiles/1/progress" -> json("""{"error":"Try again"}""", HttpStatusCode.ServiceUnavailable)
                "/api/streams/job-1" -> json("""{"done":true,"events":[]}""")
                else -> if (path.endsWith("/source-ranking")) json("""{"streams":[]}""") else json("""{"error":"not in this fixture"}""", HttpStatusCode.NotFound)
            }
        }
        private val remote = RemoteConnection("https://watch.example", Store(), client, browserMode = false)
        val network = MutableStateFlow(DownloadNetwork.Unmetered)
        private val engine = downloaded?.let { cards ->
            val files = MemoryFiles()
            val records = cards.map { card -> DownloadRecord(id = downloadId("1", card), profileId = "1", card = card, seriesTitle = series.title,
                state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, url = "https://cdn.test/1", addedAtMillis = 1) }
            records.forEach { files.write(it.fileName, ByteArray(10)) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records, progress = unsent)))
            DownloadEngine(files, client, network, clock.scope, clock = { FakeDownloads.NOW }, retryDelays = listOf(10), saveDelayMillis = 10)
        }
        private val platform = when {
            surface.desktop -> defaultClientPlatform()
            surface.television -> ClientPlatform.AndroidTv
            else -> ClientPlatform.AndroidPhone
        }
        val controller = ApplicationController(clock.scope, Store(), downloads = engine, playbackPlatform = platform).also {
            it.capability = { clock.away { deviceCapability() } }
        }
        private var previousLoader: ImageLoader? = null
        private var appLoader: ImageLoader? = null
        private var frame = 0L
        val scene: ImageComposeScene

        init {
            clock.act {
                val boot = remote.bootstrap()
                controller.connection = remote
                controller.accept(boot)
            }
            scene = uiScene(surface.width, surface.height) {
                val context = LocalPlatformContext.current
                remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
                App(television = surface.television, desktopChrome = surface.desktop, providedController = controller, manageControllerLifecycle = false)
                appLoader = SingletonImageLoader.get(context)
            }
            if (surface.screen != Screen.Home) clock.act { controller.navigate(surface.screen) }
            surface.segment?.let { label -> until("the $label segment") { clickable(label) != null }; click(label) }
            until("the finished card on $surface") { clickable(finished.title) != null && !controller.state.value.busy }
        }

        fun frames(count: Int = 2) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
        private fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun labels(): List<String> = nodes().map { it.semanticsLabel() }
        private fun clickable(label: String) = nodes().firstOrNull {
            it.config.contains(SemanticsActions.OnClick) && (it.semanticsLabel().contains(label, ignoreCase = true) ||
                it.children.any { child -> child.semanticsLabel().contains(label, ignoreCase = true) })
        }
        private fun click(label: String) =
            assertTrue(assertNotNull(clickable(label), "no '$label' on $surface: ${labels()}").config[SemanticsActions.OnClick].action?.invoke() == true)
        fun until(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(clock, from = frame, what = { "$what on $surface: ${state.summary()} ${labels()}" }, condition = condition)
        }
        fun showsPending() = nodes().any { PENDING_PLAYBACK_LABEL in it.semanticsLabel() || it.config.getOrNull(SemanticsProperties.StateDescription) == PENDING_PLAYBACK_LABEL }
        // A started player needs a desktop window, so nothing renders while it opens.
        fun playing() = clock.until("playback on $surface") { state.playback != null }
        fun answered() = clock.until("the answer to the press on $surface") { controller.continueJob?.isActive != true }
        fun press() = click(finished.title)
        fun choose(label: String) { until("the $label menu item") { clickable(label) != null }; click(label) }
        fun goOffline() {
            clock.act {
                unreachable = true
                network.value = DownloadNetwork.None
                controller.backendOutcome(false)
            }
            until("the app to notice it is offline") { controller.state.value.offline }
        }
        fun comeBack() {
            clock.act {
                unreachable = false
                network.value = DownloadNetwork.Unmetered
                controller.backendOutcome(true)
            }
            until("the app to notice it is back") { !controller.state.value.offline }
        }
        fun holdTitle() { titleHeld = CompletableDeferred() }
        fun releaseTitle() { titleHeld?.complete(Unit) }
        fun titleReads() = titleAsked.snapshot()
        fun startsNothingFor(duration: Duration, why: String) {
            val end = clock.now + duration
            while (clock.now < end) {
                assertTrue(offered.isEmpty(), "$why: started ${offered}")
                frames(1)
                clock.pass(FRAME)
            }
            assertTrue(offered.isEmpty(), "$why: started ${offered}")
        }
        fun castToTheTelevision() {
            controller.cast.attach(ConnectedTelevision())
            until("the cast session") { controller.cast.state.value.connected }
            controller.updateState { it.copy(preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best"))) }
        }
        val state get() = controller.state.value
        val offered get() = listOfNotNull(state.sourceTitle?.identity?.id, state.playback?.id) + searched.snapshot()

        fun save(name: String) {
            val dir = System.getenv("VIPTV_FINISHED_CARD_CAPTURE_DIR")?.let(::File) ?: return
            frames(30); dir.mkdirs()
            scene.render(frame++ * FRAME_NANOS).use { image -> image.encodeToData()!!.use { File(dir, "$name-$surface.png").writeBytes(it.bytes) } }
            pumpSceneEvents()
        }

        override fun close() {
            scene.close(); clock.close(); remote.close()
            appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
    }

    private fun ApplicationState.summary() = "$screen title=${sourceTitle?.identity?.id} playing=${playback?.id} pending=$pendingAction error=$error notice=${notice?.text}"

    private fun Shell.showsDetailsOfTheFinishedEpisode(why: String, notice: String?) {
        until("Details $why") { state.screen == Screen.Details && !state.busy && controller.continueJob?.isActive != true }
        assertEquals(series.identity.id, state.detail?.item?.let { it.parent_identity ?: it.identity }?.id, "$surface, $why: the show")
        assertEquals(DetailFocus(1, 1), state.detailFocus ?: state.detail?.item?.identity?.episode?.let { DetailFocus(it.season, it.episode) },
            "$surface, $why: Details is on the finished episode")
        assertEquals(notice, state.notice?.text, "$surface, $why")
        assertNull(state.pendingAction, "$surface, $why: nothing keeps spinning")
        assertEquals(emptyList(), offered, "$surface, $why: the finished episode never starts by itself")
    }

    private fun Shell.drawsWhy(moment: String) {
        frames(1)
        assertTrue(labels().any { OFFLINE_PAGE_NO_NETWORK in it }, "$surface, $moment: the page says why: ${labels()}")
    }

    @Test fun aFinishedCardPlaysTheNextEpisodeOnEverySurface() {
        for (surface in Surface.entries) Shell(surface).use { app ->
            app.press()
            app.until("the next episode's sources") { app.state.screen == Screen.Sources }
            assertEquals(second.identity, app.state.sourceTitle?.identity, "$surface plays the episode after the finished one")
            app.save("next-episode")
            assertFalse(app.state.playPending(watched), "$surface: the finished episode is not marked as starting")
            assertEquals(listOf(watched.identity.id), app.asked.snapshot(), "$surface asked what follows the finished episode")
            assertFalse(watched.identity.id in app.searched.snapshot(), "$surface never looks for the finished episode's sources")
        }
    }

    @Test fun thePressedCardIsPendingInTheSameFrameAndIgnoresASecondPress() {
        for (surface in Surface.entries) {
            val held = CompletableDeferred<Unit>()
            Shell(surface) { Reply(ContinuationStatus.NEXT, second, held = held) }.use { app ->
                app.save("before-press")
                app.press()
                assertTrue(app.state.playPending(watched), "$surface: the press shows on the card at once")
                app.frames()
                assertTrue(app.showsPending(), "$surface shows the pending state: ${app.labels()}")
                app.save("pending")
                app.press()
                app.until("the question to reach the server") { app.asked.size > 0 }
                held.complete(Unit)
                app.until("the next episode's sources") { app.state.screen == Screen.Sources }
                assertEquals(listOf(watched.identity.id), app.asked.snapshot(), "$surface: the second press asked nothing")
                assertEquals(second.identity, app.state.sourceTitle?.identity, "$surface")
            }
        }
    }

    @Test fun whileCastingThePressedCardStaysPendingUntilTheSearchEnds() {
        Shell(Surface.PhoneHome).use { app ->
            val held = CompletableDeferred<Unit>().also { app.searchHeld = it }
            app.castToTheTelevision()
            app.press()
            app.until("the search for the next episode") { app.searched.size > 0 }
            app.frames()
            assertEquals(Screen.Home, app.state.screen)
            assertTrue(app.state.playPending(watched) && app.showsPending(), "the pressed card keeps its pending state: ${app.labels()}")
            app.press()
            held.complete(Unit)
            app.until("the next episode's sources") { app.state.screen == Screen.Sources }
            assertEquals(listOf(watched.identity.id), app.asked.snapshot(), "the second press asked nothing")
            assertEquals(second.identity, app.state.sourceTitle?.identity)
            assertNull(app.state.pendingAction)
        }
    }

    @Test fun withoutANextEpisodeDetailsOpensOnTheFinishedOne() {
        val notices = mapOf(ContinuationStatus.CAUGHTUP to null, ContinuationStatus.UPCOMING to null, ContinuationStatus.UNAVAILABLE to NEXT_EPISODE_NOT_FOUND)
        for (surface in Surface.entries) for ((status, notice) in if (surface == Surface.PhoneHome) notices.toList() else notices.toList().takeLast(1))
            Shell(surface) { Reply(status, second.takeIf { status == ContinuationStatus.UPCOMING }) }.use { app ->
                app.press()
                app.showsDetailsOfTheFinishedEpisode("$status", notice)
                app.save("details-$status")
            }
    }

    @Test fun anAnnouncedEpisodeOpensDetailsWithoutAsking() {
        val announced = NextEpisode(second.identity, released_at_millis = Long.MAX_VALUE / 2)
        for (surface in listOf(Surface.PhonePage, Surface.TvPage)) Shell(surface, announced = announced).use { app ->
            app.until("the announced date") { app.state.continueNext[watched] != null }
            app.press()
            app.showsDetailsOfTheFinishedEpisode("announced", null)
            assertEquals(0, app.asked.size, "$surface already knew the next episode is not out")
        }
    }

    @Test fun aFailedOrSlowAnswerEndsInDetails() {
        for (surface in listOf(Surface.PhoneHome, Surface.TvHome)) {
            Shell(surface) { Reply(http = HttpStatusCode.BadGateway) }.use { app ->
                app.press()
                app.showsDetailsOfTheFinishedEpisode("failed", NEXT_EPISODE_NOT_FOUND)
            }
            Shell(surface) { Reply(ContinuationStatus.NEXT, second, held = CompletableDeferred()) }.use { app ->
                app.controller.continueAnswerMillis = 100
                app.press()
                app.showsDetailsOfTheFinishedEpisode("slow", NEXT_EPISODE_NOT_FOUND)
            }
        }
    }

    @Test fun leavingBeforeTheAnswerStartsNothing() {
        val held = CompletableDeferred<Unit>()
        Shell(Surface.PhoneHome) { Reply(ContinuationStatus.NEXT, second, held = held) }.use { app ->
            app.press()
            app.until("the question to reach the server") { app.asked.size > 0 }
            app.clock.act { app.controller.navigate(Screen.Search) }
            held.complete(Unit)
            app.answered()
            assertEquals(Screen.Search, app.state.screen)
            assertEquals(emptyList(), app.offered)
            assertNull(app.state.pendingAction)
        }
    }

    @Test fun aServerWithoutTheNextEpisodeEndpointUsesTheEpisodeList() {
        Shell(Surface.PhoneHome) { Reply(http = HttpStatusCode.NotFound) }.use { app ->
            app.press()
            app.until("the next episode's sources") { app.state.screen == Screen.Sources }
            assertEquals(second.identity, app.state.sourceTitle?.identity)
        }
        val finale = third.copy(title = series.title, badges = listOf("Watched"))
        Shell(Surface.PhoneHome, finale) { Reply(http = HttpStatusCode.NotFound) }.use { app ->
            app.press()
            app.until("Details") { app.state.screen == Screen.Details && !app.state.busy }
            assertEquals(DetailFocus(1, 3), app.state.detailFocus)
            assertNull(app.state.notice, "the end of the show is no failure")
        }
    }

    @Test fun offlineADownloadedNextEpisodePlays() {
        for (surface in Surface.entries) Shell(surface, downloaded = listOf(first, third, second)).use { app ->
            app.goOffline()
            app.press()
            app.playing()
            assertEquals(second.identity, app.state.sourceTitle?.identity, "$surface")
            assertTrue(app.state.playback!!.uri.startsWith("file://"), "$surface plays the copy on this device")
            assertEquals(0, app.asked.size, "$surface asks no server")
        }
    }

    @Test fun offlineWithoutADownloadedNextEpisodeOpensDetails() {
        for (surface in Surface.entries) Shell(surface, downloaded = listOf(first)).use { app ->
            app.goOffline()
            app.drawsWhy("on the first frame offline")
            app.press()
            app.answered()
            assertEquals(Screen.Details, app.state.screen)
            repeat(30) { app.drawsWhy("on frame ${it + 1} of Details") }
            app.showsDetailsOfTheFinishedEpisode("offline", null)
            app.save("offline-details")
            app.holdTitle()
            app.comeBack()
            app.clock.act { app.controller.retryDetails() }
            app.until("the held title read") { app.titleReads().isNotEmpty() }
            app.startsNothingFor(1.seconds, "$surface, while the title's episodes load: the finished episode is not searched")
            app.releaseTitle()
            app.until("the episodes after coming back") { app.state.detail?.episodes?.size == 3 }
            assertEquals(DetailFocus(1, 1), app.state.detailFocus, "$surface: Details stays on the finished episode")
            app.until("the next episode's source search") { app.searched.size == 1 }
            assertEquals(listOf(second.identity.id), app.searched.snapshot(), "$surface: the page searched once, for the episode it shows")
            assertFalse(watched.identity.id in app.offered, "$surface: coming back starts nothing")
        }
    }

    @Test fun aDownloadedNextEpisodeIsOfferedOnlineAndCoversAFailedAnswer() {
        for (reply in listOf(Reply(ContinuationStatus.NEXT, second), Reply(http = HttpStatusCode.BadGateway)))
            Shell(Surface.PhoneHome, downloaded = listOf(first, second)) { reply }.use { app ->
                app.press()
                app.until("the downloaded next episode in the source selection") { app.state.pickerDownload != null }
                assertEquals(Screen.Sources, app.state.screen)
                assertEquals(second.identity, app.state.sourceTitle?.identity)
            }
    }

    @Test fun afterARestartAStaleHomeStillMovesOnFromTheEpisodeFinishedHere() {
        val finish = OfflineProgress("1", second, 1_420_000, 1_420_000, ended = true, atMillis = FakeDownloads.NOW)
        val resuming = second.copy(title = series.title, subtitle = "S1 E2 · 12m left", progress = 0.4)
        val following: (String) -> Reply = { id -> Reply(ContinuationStatus.NEXT, if (id == second.identity.id) third else second) }
        for (surface in Surface.entries) for (stale in listOf(resuming, watched)) Shell(surface, stale, downloaded = emptyList(), unsent = listOf(finish), answer = following).use { app ->
            app.press()
            app.until("the sources of the episode after the finish on this device") { app.state.screen == Screen.Sources }
            assertEquals(third.identity, app.state.sourceTitle?.identity, "$surface with a stale ${stale.subtitle}")
        }
    }

    @Test fun playInTheCardMenuUsesTheSameDecision() {
        for (surface in listOf(Surface.PhoneHome, Surface.PhonePage, Surface.PhoneLibrary)) Shell(surface).use { app ->
            app.choose("More actions")
            app.choose("Play")
            app.until("the next episode's sources") { app.state.screen == Screen.Sources }
            assertEquals(second.identity, app.state.sourceTitle?.identity, "$surface")
        }
    }

    @Test fun aWatchedEpisodePlayedOnPurposeStillReplays() {
        Shell(Surface.PhoneHome, downloaded = listOf(first)).use { app ->
            app.clock.act { app.controller.playDownload(downloadId("1", first)) }
            app.playing()
            assertEquals(first.identity, app.state.sourceTitle?.identity)
        }
        Shell(Surface.PhoneHome) { Reply(ContinuationStatus.CAUGHTUP) }.use { app ->
            app.press()
            app.until("Details with its episodes") { app.state.screen == Screen.Details && app.state.detail?.episodes.orEmpty().size == 3 && !app.state.busy }
            app.choose("1. Chapter 1")
            app.until("the watched episode's sources") { app.state.screen == Screen.Sources }
            assertEquals(first.identity, app.state.sourceTitle?.identity)
        }
    }

    private companion object {
        val home = Scope("viptv:remote", "account", "1", 1)
        val origin = MetadataOrigin("stremio", "addon:4", "c".repeat(32))
        val series = Card(MediaIdentity("tt10000001", "series", listOf(ExternalId("imdb", "tt10000001"))), provider_id = "addon:4",
            title = "Harbour Lights", badges = emptyList(), metadata_origin = origin)
        fun episode(number: Long) = series.copy(identity = MediaIdentity("tt10000001:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
            parent_identity = series.identity, title = "Chapter $number", released_at_millis = 1_000_000_000_000L + number)
        val first = episode(1)
        val second = episode(2)
        val third = episode(3)
        val watched = first.copy(title = series.title, subtitle = "S1 E1 · Chapter 1", badges = listOf("Watched"))
    }
}
