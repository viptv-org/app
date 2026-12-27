package org.viptv.app

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.runner.RunWith
import org.viptv.app.connection.Bootstrap
import org.viptv.app.connection.HistoryCorrection
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProgressCorrection
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.defaultLibraryQuery
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.QuietWork
import org.viptv.app.state.Screen
import org.viptv.app.state.clearHistory
import org.viptv.app.state.continueWatching
import org.viptv.app.state.correctHistory
import org.viptv.app.state.isFinished
import org.viptv.app.state.isResuming
import org.viptv.app.state.isSaved
import org.viptv.app.state.libraryQuery
import org.viptv.app.state.loadLibraryPage
import org.viptv.app.state.readContinueWatching
import org.viptv.app.state.readHistory
import org.viptv.app.state.removeFromContinueWatching
import org.viptv.app.state.removeFromMyList
import org.viptv.app.state.requestQuiet
import org.viptv.app.state.saveTarget
import org.viptv.app.state.toggleFavorite
import org.viptv.app.state.toggleWatched
import org.viptv.app.state.undoRemoval
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CatalogPage
import org.viptv.engine.wire.ContinuationEntry
import org.viptv.engine.wire.ContinuationPage
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.LibraryMembershipSnapshot
import org.viptv.engine.wire.LibraryQuery
import org.viptv.engine.wire.LibrarySnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.QueueVisibilityReceipt
import org.viptv.engine.wire.RowState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(CaseRunner::class)
internal class ListChangesDuringRefreshTest {
    internal enum class Host { Device, Sync, SyncWithHome, OlderServer }
    internal enum class Titles { ContinueWatching, MyList }
    internal data class Case(val host: Host, val titles: Titles) { override fun toString() = "$titles, $host" }

    private val hosts = Host.entries
    private val cases = Titles.entries.flatMap { titles -> hosts.map { Case(it, titles) } }

    private enum class Call { Refresh, Page, History, Write }
    private class Hold { var reached = false; val release = CompletableDeferred<Unit>() }

    private class Shelf {
        var continuing = (1..4).map(ListRemovalHost::continueCard)
        var saved = (1..4).map(ListRemovalHost::libraryCard)
        var watched = continuing
        var watchedAfterTheClear = emptyList<Card>()
        var finished = emptySet<String>()
        var refuses = false
        var unreadable = false
        var writes = 0
        private var revision = 1
        private val holds = mutableMapOf<Call, Hold>()

        fun hold(call: Call) = Hold().also { holds[call] = it }

        // The answer is the one the host had when the call reached it.
        suspend fun <T> answer(call: Call, value: T): T {
            holds.remove(call)?.let { it.reached = true; it.release.await() }
            return value
        }

        suspend fun write(change: () -> Unit): Boolean {
            writes++
            answer(Call.Write, Unit)
            if (!refuses) change()
            return !refuses
        }

        fun list(card: Card, listed: Boolean, titles: Titles) {
            fun List<Card>.changed() = (filterNot { it.title == card.title } + listOf(card).filter { listed }).sortedBy { it.title }
            if (titles == Titles.MyList) saved = saved.changed() else continuing = continuing.changed()
            revision++
        }

        fun finish(card: Card) {
            continuing = continuing.map { if (it.title == card.title) next(it) else it }
            finished += card.title
            revision++
        }

        fun clearHistory() {
            continuing = watchedAfterTheClear
            watched = watchedAfterTheClear
            finished = emptySet()
            revision++
        }

        val revisions get() = mapOf("library" to "$revision", "configuration" to "1", "addons" to "1", "policy" to "1", "preferences" to "1", "profiles" to "1")
        val home get() = HomeSnapshot(ListRemovalHost.scope, 1, rows = listOf(
            HomeRow(id = "continue", title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = continuing),
            HomeRow(id = "favorites", title = "My List", provider_id = "library", state = RowState.READY, cards = saved)), complete = true)
        val membership get() = LibraryMembershipSnapshot(saved.map { it.identity }, 1, complete = true)
        fun page(type: String) = LibrarySnapshot(ListRemovalHost.scope, 1, defaultLibraryQuery().copy(type = type),
            saved.filter { type == "all" || it.identity.kind == type }, complete = true, availability = Availability.AVAILABLE)
        val continuation get() = ContinuationPage(ListRemovalHost.scope, 1,
            continuing.map { ContinuationEntry(it, ListRemovalHost.record(it), ContinuationStatus.RESUME) }, null, complete = true)
    }

    private class Device(private val shelf: Shelf, native: LocalConnection) : LocalConnection by native {
        private suspend fun write(change: () -> Unit) { if (!shelf.write(change)) throw LocalFailure("The device is full.") }
        override suspend fun bootstrap(profile: String?) = Bootstrap(listOf(Profile("1", "Viewer", null)), "1", shelf.home, continuation = shelf.continuation)
        override suspend fun refreshHome(profile: String) = shelf.home
        override suspend fun history(profile: String) = shelf.answer(Call.History, shelf.watched.map {
            HistoryDisplay(HistoryEntry(it, WATCHED_AT), "Today", watched = it.title in shelf.finished)
        })
        override suspend fun clearHistory(profile: String) = write { shelf.clearHistory() }
        override suspend fun continuation(profile: String, offset: Int, limit: Int) = shelf.answer(Call.Page, shelf.continuation)
        override suspend fun libraryMembership(profile: String) = if (shelf.unreadable) throw LocalFailure("The device is busy.") else shelf.membership
        override suspend fun library(profile: String) = shelf.answer(Call.Refresh, shelf.saved)
        override suspend fun libraryPage(profile: String, query: LibraryQuery) = shelf.answer(Call.Page, shelf.page(query.type))
        override suspend fun removeFromContinueWatching(profile: String, card: Card) = write { shelf.list(card, false, Titles.ContinueWatching) }
        override suspend fun returnToContinueWatching(profile: String, card: Card) = write { shelf.list(card, true, Titles.ContinueWatching) }
        override suspend fun correctProgress(profile: String, display: HistoryDisplay, correction: HistoryCorrection): ProgressCorrection {
            write { shelf.finish(display.entry.card) }
            return ProgressCorrection(1_500.0, 1_500.0, watched = true, resumeActive = false, completionOnly = false, watchDateKnown = true)
        }
        override suspend fun saveFavorite(profile: String, card: Card) = write { shelf.list(card, true, Titles.MyList) }
        override suspend fun removeFavorite(profile: String, card: Card) = write { shelf.list(card, false, Titles.MyList) }
    }

    private class Server(private val shelf: Shelf, private val host: Host) {
        private val ids get() = JsonArray(shelf.saved.map { JsonPrimitive("${it.identity.kind}:${it.identity.id}") })

        private fun sync() = buildJsonObject {
            put("revisions", Json.encodeToJsonElement(shelf.revisions))
            put("continue_has_more", false); put("saved_ids", ids)
            if (host == Host.SyncWithHome) put("home_shell", buildJsonObject {
                Json.encodeToJsonElement(shelf.home).jsonObject.forEach(::put)
                put("next_row_offset", JsonNull)
            })
            else { put("continue_cards", Json.encodeToJsonElement(shelf.continuing)); put("favorites_cards", Json.encodeToJsonElement(shelf.saved)) }
        }

        private fun history() = JsonArray(shelf.watched.map { card ->
            buildJsonObject { put("card", Json.encodeToJsonElement(card)); put("updated_at_millis", WATCHED_AT); put("watched", card.title in shelf.finished) }
        })

        private fun bootstrap() = buildJsonObject {
            put("identity", buildJsonObject {
                put("profiles", buildJsonArray { add(buildJsonObject { put("id", "1"); put("name", "Viewer") }) })
                put("profile_id", "1")
            })
            put("integrations", JsonArray(emptyList())); put("revisions", Json.encodeToJsonElement(shelf.revisions))
            put("home", Json.encodeToJsonElement(shelf.home)); put("continuation", Json.encodeToJsonElement(shelf.continuation))
            put("library", Json.encodeToJsonElement(CatalogPage(shelf.saved, null, complete = true)))
            put("library_membership", Json.encodeToJsonElement(shelf.membership))
        }

        suspend fun MockRequestHandleScope.reply(request: HttpRequestData): HttpResponseData {
            val path = request.url.encodedPath
            val body = (request.body as? TextContent)?.let { Json.parseToJsonElement(it.text).jsonObject }
            suspend fun written(answer: String = "{}", change: () -> Unit) = if (shelf.write(change)) json(answer) else json("{}", HttpStatusCode.InternalServerError)
            return when {
                path == "/api/v4/profiles/1/sync" -> json(shelf.answer(Call.Refresh, "${sync()}"))
                path == "/api/bootstrap" -> json(shelf.answer(Call.Refresh, "${bootstrap()}"))
                path == "/api/v4/profiles/1/history" -> json(shelf.answer(Call.History, "${buildJsonObject { put("entries", history()) }}"))
                path == "/api/profiles/1/history" -> if (request.method == HttpMethod.Delete) written { shelf.clearHistory() }
                    else json(shelf.answer(Call.History, "${history()}"))
                path == "/api/profiles/1/continue" -> json(shelf.answer(Call.Page, Json.encodeToString(shelf.continuation)))
                path == "/api/profiles/1/library/membership" -> if (shelf.unreadable) json("{}", HttpStatusCode.InternalServerError) else json(Json.encodeToString(shelf.membership))
                path == "/api/profiles/1/continue/visibility" -> {
                    val hidden = body!!.getValue("hidden").jsonPrimitive.boolean
                    val title = Json.decodeFromJsonElement<MediaIdentity>(body.getValue(if (hidden) "parent_identity" else "identity"))
                    val card = (1..4).map(ListRemovalHost::continueCard).single { it.parent_identity == title }
                    written(Json.encodeToString(QueueVisibilityReceipt(ListRemovalHost.scope, 2, title, hidden))) { shelf.list(card, !hidden, Titles.ContinueWatching) }
                }
                path == "/api/profiles/1/progress/correct" -> written("""{"watched":true}""") {
                    shelf.finish((1..4).map(ListRemovalHost::continueCard).single { it.identity.id == body!!.getValue("id").jsonPrimitive.content })
                }
                request.method == HttpMethod.Put -> written {
                    shelf.list(Json.decodeFromJsonElement<Card>(body!!.getValue("card")), true, Titles.MyList)
                }
                request.method == HttpMethod.Delete -> written {
                    shelf.list(shelf.saved.single { path.endsWith("/${it.identity.id}") }, false, Titles.MyList)
                }
                path == "/api/profiles/1/library" -> json(shelf.answer(Call.Page, Json.encodeToString(shelf.page(request.url.parameters["type"] ?: "all"))))
                else -> json("{}", HttpStatusCode.NotFound)
            }
        }

        private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private inner class Viewer(private val case: Case) {
        val fixture = LocalSetupFixture()
        val shelf = Shelf()
        val controller = fixture.controller()
        private val clock = fixture.clock
        private val state get() = controller.state.value

        fun open() {
            if (case.host == Host.Device) controller.local = Device(shelf, fixture.local)
            else controller.connection = Server(shelf, case.host).let { server ->
                RemoteConnection("https://watch.example", fixture.store, clock.server { request -> with(server) { reply(request) } }, browserMode = false)
            }
            speakItsProtocol()
            controller.mutable.value = ApplicationState(screen = if (case.titles == Titles.MyList) Screen.Library else Screen.ContinueWatching, selectedProfile = "1", home = shelf.home)
            refresh()
            readPage()
        }

        // The fake server only has the older start-up read, which turns the newer protocol off.
        private fun speakItsProtocol() { controller.connection?.v4Supported = case.host != Host.OlderServer }

        fun refresh() { controller.requestQuiet(QuietWork.Refresh); clock.settle() }
        fun readPage() {
            controller.scope.launch { if (case.titles == Titles.MyList) controller.loadLibraryPage(refresh = true) else controller.readContinueWatching() }
            clock.settle()
        }
        fun held(call: Call, action: () -> Unit) = shelf.hold(call).also { action(); clock.settle(); assertTrue(it.reached, "$call began") }
        fun release(hold: Hold) { hold.release.complete(Unit); clock.settle() }

        fun remove(number: Int = 2) {
            if (case.titles == Titles.MyList) controller.removeFromMyList(ListRemovalHost.libraryCard(number))
            else controller.removeFromContinueWatching(ListRemovalHost.continueCard(number))
            clock.settle()
        }
        fun mark(number: Int = 2) { controller.toggleWatched(ListRemovalHost.continueCard(number)); clock.settle() }
        fun clearHistory() { controller.clearHistory(); clock.settle(); speakItsProtocol() }
        fun openHistory() { controller.mutable.value = state.copy(screen = Screen.History) }
        fun readHistory() { controller.scope.launch { controller.readHistory() }; clock.settle() }
        fun markHistory() { controller.correctHistory(state.history.single { it.entry.card.title == "Show 02" }, HistoryCorrection.Watched); clock.settle() }
        fun olderHistoryRead(): Hold {
            openHistory()
            elsewhere(2, listed = false)
            refresh()
            elsewhere(2, listed = true)
            return held(Call.History) { refresh() }
        }
        fun undo() { controller.undoRemoval(); clock.settle() }
        fun removeSaved(card: Card) { controller.removeFromMyList(card); clock.settle() }
        fun filterBySeries() { controller.libraryQuery(defaultLibraryQuery().copy(type = "series")); clock.settle() }
        fun writing(card: Card) = state.mutations.isPending(saveTarget(card))
        fun offersUndo() = state.myListUndo != null
        fun toggle(card: Card) { controller.toggleFavorite(card); clock.settle() }
        fun elsewhere(number: Int, listed: Boolean) =
            shelf.list(if (case.titles == Titles.MyList) ListRemovalHost.libraryCard(number) else ListRemovalHost.continueCard(number), listed, case.titles)

        fun filteredShows(page: List<Int>, all: List<Int>, at: String) {
            fun titles(numbers: List<Int>) = numbers.map { "Show %02d".format(it) }
            assertEquals(titles(page), state.libraryPage?.cards?.map { it.title }, "the filtered page $at")
            assertEquals(titles(all), state.library.map { it.title }, "My List $at")
        }

        fun shows(vararg numbers: Int, at: String) {
            listsShow(*numbers, at = at)
            if (case.titles == Titles.MyList)
                assertEquals(numbers.toList(), (1..SPARE).filter { state.isSaved(ListRemovalHost.libraryCard(it)) }, "saved titles $at")
        }

        fun listsShow(vararg numbers: Int, at: String) {
            val row = state.home!!.rows.find { it.id == if (case.titles == Titles.MyList) "favorites" else "continue" }?.cards
            val lists = if (case.titles == Titles.MyList) mapOf("My List" to state.library, "the My List page" to state.libraryPage?.cards)
                else mapOf("its list" to state.continueWatching?.cards)
            val titles = numbers.map { "Show %02d".format(it) }
            for ((place, cards) in mapOf("the row on Home" to row) + lists) assertEquals(titles, cards?.map { it.title }, "$place $at")
        }

        fun showsEpisodes(at: String, numbers: IntRange = 1..4, second: (Card) -> Boolean) {
            for ((place, cards) in mapOf("the row on Home" to state.home!!.rows.single { it.id == "continue" }.cards, "its list" to state.continueWatching?.cards)) {
                assertEquals(numbers.map { "Show %02d".format(it) }, cards?.map { it.title }, "$place $at")
                cards!!.forEach { card -> assertTrue(if (card.title == "Show 02") second(card) else card.unfinished(), "$place $at: ${card.title} ${card.identity.id} ${card.progress} ${card.badges}") }
            }
        }

        fun historyShows(vararg numbers: Int, at: String) =
            assertEquals(numbers.map { "Show %02d".format(it) }, state.history.map { it.entry.card.title }, "the history $at")

        fun historyShowsWatched(watched: Boolean, at: String) {
            historyShows(2, at = at)
            assertEquals(listOf(watched), state.history.map { it.watched }, "watched in the history $at")
        }

        fun agreesAfterARefresh(vararg numbers: Int) { refresh(); shows(*numbers, at = "after the next refresh") }
    }

    private fun viewer(case: Case, check: Viewer.() -> Unit) = Viewer(case).run {
        try { open(); shows(1, 2, 3, 4, at = "at first"); check() } finally { fixture.close(controller) }
    }

    @Test @Each("cases") fun aRemovedTitleStaysAwayWhenAnOlderReadArrives(case: Case) = viewer(case) {
        val read = held(Call.Refresh) { refresh() }
        remove()
        shows(1, 3, 4, at = "after the removal")
        release(read)
        shows(1, 3, 4, at = "after the older read")
        agreesAfterARefresh(1, 3, 4)
    }

    @Test @Each("cases") fun aTitleStaysAwayWhileItsRemovalIsPending(case: Case) = viewer(case) {
        val write = held(Call.Write) { remove() }
        refresh()
        shows(1, 3, 4, at = "while the removal is pending")
        release(write)
        shows(1, 3, 4, at = "after the removal")
        agreesAfterARefresh(1, 3, 4)
    }

    @Test @Each("cases") fun aTitleComesBackOnceWhenItsRemovalFails(case: Case) {
        for (readArrivesFirst in listOf(true, false)) viewer(case) {
            shelf.refuses = true
            val read = held(Call.Refresh) { refresh() }
            val write = held(Call.Write) { remove() }
            if (readArrivesFirst) {
                release(read)
                shows(1, 3, 4, at = "while the removal is pending")
                release(write)
            } else {
                release(write)
                shows(1, 2, 3, 4, at = "after the failed removal")
                release(read)
            }
            shows(1, 2, 3, 4, at = "after both")
            agreesAfterARefresh(1, 2, 3, 4)
        }
    }

    @Test @Each("cases") fun aTitleTheViewerBroughtBackStaysWhenAnOlderReadArrives(case: Case) = viewer(case) {
        remove()
        val read = held(Call.Refresh) { refresh() }
        undo()
        shows(1, 2, 3, 4, at = "after the undo")
        release(read)
        shows(1, 2, 3, 4, at = "after the older read")
        agreesAfterARefresh(1, 2, 3, 4)
    }

    @Test @Each("cases") fun aTitleStaysWhileItsUndoIsPending(case: Case) = viewer(case) {
        remove()
        val write = held(Call.Write) { undo() }
        refresh()
        shows(1, 2, 3, 4, at = "while the undo is pending")
        release(write)
        shows(1, 2, 3, 4, at = "after the undo")
        agreesAfterARefresh(1, 2, 3, 4)
    }

    @Test @Each("cases") fun aTitleStaysAwayWhenItsUndoFails(case: Case) = viewer(case) {
        val read = held(Call.Refresh) { refresh() }
        remove()
        shelf.refuses = true
        val write = held(Call.Write) { undo() }
        shows(1, 2, 3, 4, at = "while the undo is pending")
        release(write)
        shows(1, 3, 4, at = "after the failed undo")
        release(read)
        shows(1, 3, 4, at = "after the older read")
        agreesAfterARefresh(1, 3, 4)
    }

    @Test @Each("cases") fun aPageThatWasReadBeforeTheRemovalDoesNotBringTheTitleBack(case: Case) = viewer(case) {
        val page = held(Call.Page) { readPage() }
        remove()
        release(page)
        shows(1, 3, 4, at = "after the older page")
    }

    @Test @Each("cases") fun aReadThatBeganAfterTheChangeDecides(case: Case) = viewer(case) {
        remove()
        elsewhere(2, listed = true)
        refresh(); readPage()
        shows(1, 2, 3, 4, at = "after it came back elsewhere")
        remove(); undo()
        elsewhere(2, listed = false)
        refresh(); readPage()
        shows(1, 3, 4, at = "after it left elsewhere")
    }

    @Test @Each("cases") fun aFailedRemovalBringsBackOnlyItsOwnTitle(case: Case) = viewer(case) {
        val write = held(Call.Write) { remove() }
        shelf.refuses = true
        elsewhere(4, listed = false)
        refresh(); readPage()
        shows(1, 3, at = "while the removal is pending")
        release(write)
        shows(1, 2, 3, at = "after the failed removal")
    }

    @Test @Each("hosts") fun aTitleSavedOrUnsavedElsewhereInTheAppOutlivesAnOlderRead(host: Host) = viewer(Case(host, Titles.MyList)) {
        val added = ListRemovalHost.libraryCard(SPARE).copy(metadata_origin = null)
        val before = held(Call.Refresh) { refresh() }
        toggle(added)
        shows(1, 2, 3, 4, SPARE, at = "after it was saved")
        release(before)
        shows(1, 2, 3, 4, SPARE, at = "after the older read")
        val between = held(Call.Refresh) { refresh() }
        toggle(added)
        shows(1, 2, 3, 4, at = "after it was unsaved")
        release(between)
        shows(1, 2, 3, 4, at = "after the second older read")
        agreesAfterARefresh(1, 2, 3, 4)
    }

    private fun Card.unfinished() = identity.episode!!.episode == 2L && !isFinished() && isResuming()
    private fun Card.movedOn() = identity.episode!!.episode == 3L && !isFinished()
    private fun Card.marked() = isFinished() || movedOn()

    @Test @Each("hosts") fun aMarkedEpisodeStaysMarkedWhenAnOlderReadArrives(host: Host) = viewer(Case(host, Titles.ContinueWatching)) {
        val older = held(Call.Refresh) { refresh() }
        mark()
        showsEpisodes("after the mark") { it.marked() }
        val following = held(Call.Refresh) { release(older) }
        showsEpisodes("after the older read") { it.marked() }
        release(following)
        showsEpisodes("after the next read") { it.movedOn() }
    }

    @Test @Each("hosts") fun anOlderPageDoesNotUndoAMark(host: Host) = viewer(Case(host, Titles.ContinueWatching)) {
        val page = held(Call.Page) { readPage() }
        mark()
        release(page)
        showsEpisodes("after the older page") { it.marked() }
    }

    @Test @Each("hosts") fun anEpisodeStaysMarkedWhileItsMarkIsPending(host: Host) = viewer(Case(host, Titles.ContinueWatching)) {
        val write = held(Call.Write) { mark() }
        refresh()
        showsEpisodes("while the mark is pending") { it.isFinished() }
        release(write)
        showsEpisodes("after the mark") { it.movedOn() }
    }

    @Test @Each("hosts") fun aRefusedMarkLeavesNothingBehindWhateverArrivesFirst(host: Host) {
        for (readArrivesFirst in listOf(true, false)) viewer(Case(host, Titles.ContinueWatching)) {
            shelf.refuses = true
            val read = held(Call.Refresh) { refresh() }
            val write = held(Call.Write) { mark() }
            if (readArrivesFirst) {
                release(read)
                showsEpisodes("while the mark is pending") { it.isFinished() }
                release(write)
            } else {
                release(write)
                showsEpisodes("after the refused mark") { it.unfinished() }
                release(read)
            }
            showsEpisodes("after both") { it.unfinished() }
        }
    }

    @Test @Each("hosts") fun aSavedUndoStaysWhenTheListsCannotBeReadAgain(host: Host) = viewer(Case(host, Titles.MyList)) {
        remove()
        shelf.unreadable = true
        undo()
        shows(1, 2, 3, 4, at = "after the undo")
        shelf.unreadable = false
        agreesAfterARefresh(1, 2, 3, 4)
    }

    @Test @Each("hosts") fun aTitleTakesOneWriteAtATime(host: Host) = viewer(Case(host, Titles.MyList)) {
        val title = ListRemovalHost.libraryCard(2).copy(metadata_origin = null)
        shelf.list(title, true, Titles.MyList)
        refresh(); readPage()
        removeSaved(title)
        val undo = held(Call.Write) { undo() }
        assertTrue(writing(title), "the star waits for the undo")
        toggle(title)
        shows(1, 2, 3, 4, at = "after a press on the star during the undo")
        release(undo)
        removeSaved(title)
        val added = held(Call.Write) { toggle(title) }
        undo()
        assertFalse(offersUndo(), "the undo is still offered")
        release(added)
        assertEquals(4, shelf.writes)
        agreesAfterARefresh(1, 2, 3, 4)
    }

    @Test @Each("hosts") fun aTitleComesBackOnlyToThePageOfItsOwnFilter(host: Host) = viewer(Case(host, Titles.MyList)) {
        shelf.list(FILM, true, Titles.MyList)
        refresh(); readPage()
        filteredShows(page = listOf(1, 2, 3, 4), all = listOf(1, 2, 3, 4), at = "at first")
        removeSaved(FILM)
        val page = held(Call.Page) { filterBySeries() }
        val write = held(Call.Write) { undo() }
        release(page)
        filteredShows(page = listOf(1, 3, 4), all = listOf(1, 2, 3, 4), at = "while the undo is pending")
        release(write)
        filteredShows(page = listOf(1, 3, 4), all = listOf(1, 2, 3, 4), at = "after the undo")
    }

    @Test @Each("hosts") fun aRemovedTitleStaysAwayUnderEveryFilter(host: Host) = viewer(Case(host, Titles.MyList)) {
        val page = held(Call.Page) { filterBySeries() }
        val write = held(Call.Write) { remove() }
        release(page)
        filteredShows(page = listOf(1, 3, 4), all = listOf(1, 3, 4), at = "while the removal is pending")
        release(write)
        filteredShows(page = listOf(1, 3, 4), all = listOf(1, 3, 4), at = "after the removal")
    }

    @Test @Each("hosts") fun aClearedHistoryStaysAwayWhenAnOlderReadArrives(host: Host) = viewer(Case(host, Titles.ContinueWatching)) {
        val read = held(Call.Refresh) { refresh() }
        val page = held(Call.Page) { readPage() }
        clearHistory()
        shows(at = "after the clear")
        release(read)
        shows(at = "after the older read")
        release(page)
        shows(at = "after the older page")
        agreesAfterARefresh()
    }

    @Test @Each("hosts") fun theHistoryPageStaysEmptyWhenAnOlderReadArrives(host: Host) = viewer(Case(host, Titles.ContinueWatching)) {
        openHistory()
        elsewhere(2, listed = false)
        refresh()
        historyShows(1, 2, 3, 4, at = "at first")
        elsewhere(2, listed = true)
        val read = held(Call.History) { refresh() }
        clearHistory()
        historyShows(at = "after the clear")
        release(read)
        historyShows(at = "after the older read")
        shows(at = "after the older read")
    }

    @Test @Each("hosts") fun aTitleWatchedAfterTheClearStaysWhenAnOlderReadArrives(host: Host) = viewer(Case(host, Titles.ContinueWatching)) {
        val read = held(Call.Refresh) { refresh() }
        shelf.watchedAfterTheClear = listOf(ListRemovalHost.continueCard(3))
        clearHistory(); readPage()
        shows(3, at = "after the clear")
        release(read)
        shows(3, at = "after the older read")
        elsewhere(2, listed = true)
        refresh(); readPage()
        shows(2, 3, at = "after a read that began after the clear")
    }

    @Test @Each("hosts") fun aMarkMadeAfterAClearStaysWhenAnOlderReadArrives(host: Host) = viewer(Case(host, Titles.ContinueWatching)) {
        val read = held(Call.Refresh) { refresh() }
        shelf.watchedAfterTheClear = listOf(ListRemovalHost.continueCard(2))
        clearHistory(); readPage()
        showsEpisodes("after the clear", 2..2) { it.unfinished() }
        mark()
        showsEpisodes("after the mark", 2..2) { it.marked() }
        val following = held(Call.Refresh) { release(read) }
        showsEpisodes("after the older read", 2..2) { it.marked() }
        release(following)
        showsEpisodes("after the next read", 2..2) { it.movedOn() }
    }

    @Test @Each("hosts") fun aClearMadeAfterAMarkUndoesItWhenAnOlderReadArrives(host: Host) = viewer(Case(host, Titles.ContinueWatching)) {
        val read = held(Call.Refresh) { refresh() }
        mark()
        showsEpisodes("after the mark") { it.marked() }
        shelf.watchedAfterTheClear = listOf(ListRemovalHost.continueCard(2))
        clearHistory(); readPage()
        showsEpisodes("after the clear", 2..2) { it.unfinished() }
        val following = held(Call.Refresh) { release(read) }
        showsEpisodes("after the older read", 2..2) { it.unfinished() }
        release(following)
        showsEpisodes("after the next read", 2..2) { it.unfinished() }
    }

    @Test @Each("hosts") fun theHistoryPageKeepsAMarkMadeAfterAClear(host: Host) = viewer(Case(host, Titles.ContinueWatching)) {
        val read = olderHistoryRead()
        shelf.watchedAfterTheClear = listOf(ListRemovalHost.continueCard(2))
        clearHistory(); readHistory()
        historyShowsWatched(false, at = "after the clear")
        markHistory()
        historyShowsWatched(true, at = "after the mark")
        release(read)
        historyShowsWatched(true, at = "after the older read")
    }

    @Test @Each("hosts") fun theHistoryPageForgetsAMarkMadeBeforeAClear(host: Host) = viewer(Case(host, Titles.ContinueWatching)) {
        val read = olderHistoryRead()
        markHistory()
        shelf.watchedAfterTheClear = listOf(ListRemovalHost.continueCard(2))
        clearHistory(); readHistory()
        historyShowsWatched(false, at = "after the clear")
        release(read)
        historyShowsWatched(false, at = "after the older read")
    }

    @Test @Each("hosts") fun aFailedClearLeavesTheListsAsTheyAre(host: Host) = viewer(Case(host, Titles.ContinueWatching)) {
        val read = held(Call.Refresh) { refresh() }
        shelf.refuses = true
        clearHistory()
        shows(1, 2, 3, 4, at = "after the failed clear")
        release(read)
        shows(1, 2, 3, 4, at = "after the older read")
        elsewhere(2, listed = false)
        refresh(); readPage()
        shows(1, 3, 4, at = "after the next read")
    }

    private companion object {
        val FILM = ListRemovalHost.libraryCard(2).let { it.copy(identity = it.identity.copy(kind = "movie")) }
        const val SPARE = 5
        const val WATCHED_AT = 1_780_000_000_000L
        fun next(card: Card) = card.copy(identity = card.identity.copy(id = card.identity.id.dropLast(1) + "3", episode = EpisodeCoordinates("aired", 1, 3)),
            subtitle = "S1 E3", progress = null)
    }
}
