package org.viptv.app

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.runner.RunWith
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.features.settings.skipIntrosRow
import org.viptv.app.state.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@RunWith(CaseRunner::class)
internal class PreferencesPerProfileTest {
    class Host(private val origin: String, first: PreferencesSnapshot, second: PreferencesSnapshot) {
        val stored = mutableMapOf("1" to first, "2" to second)
        val written = EngineRequests<String>()
        var selected: String? = "1"
        var saving: CompletableDeferred<Unit>? = null
        var reading: CompletableDeferred<Unit>? = null
        var refusing = false
        var libraryMoved = false
        private val other = RetryServer()
        private val settings = Regex("/api/profiles/(\\w+)/preferences")

        fun changeOnAnotherDevice(profile: String) = stored.getValue(profile).let {
            stored[profile] = PreferencesSnapshot(it.revision + 1, it.preferences.copy(preferred_audio_language = "it"))
        }

        private fun bootstrap() = buildJsonObject {
            put("contract_version", 3)
            putJsonObject("identity") {
                put("account_id", "1"); put("profile_id", selected)
                putJsonArray("profiles") { stored.keys.forEach { add(buildJsonObject { put("id", it); put("name", "Viewer $it") }) } }
            }
            if (selected != null) put("home", Json.encodeToJsonElement(other.home()))
            putJsonObject("library") { putJsonArray("cards") {}; put("complete", true) }
            selected?.let { put("preferences", Json.encodeToJsonElement(stored.getValue(it))) }
        }

        private fun moved(profile: String) = buildJsonObject {
            putJsonObject("revisions") { put("preferences", stored.getValue(profile).revision.toString()) }
            put("origins", JsonArray(emptyList()))
            if (libraryMoved) {
                put("continue_cards", JsonArray(emptyList())); put("continue_has_more", false)
                put("favorites_cards", JsonArray(emptyList())); put("saved_ids", JsonArray(emptyList()))
            }
            put("preferences", Json.encodeToJsonElement(stored.getValue(profile)))
        }

        suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData {
            val path = request.url.encodedPath
            val profile = settings.matchEntire(path)?.groupValues?.get(1)
            fun body() = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            suspend fun read(answer: JsonObject) = scope.json(answer.also { reading?.await() })
            return when {
                profile != null && request.method == HttpMethod.Put -> scope.save(profile, body())
                profile != null -> read(Json.encodeToJsonElement(stored.getValue(profile)).jsonObject)
                path == "/api/bootstrap" -> read(bootstrap())
                path == "/api/v4/profiles/1/sync" -> read(moved("1"))
                path == "/api/auth/profile" -> { selected = body().getValue("profile_id").jsonPrimitive.content; scope.json(JsonObject(emptyMap())) }
                path == "/api/auth/device/login" -> scope.json(JsonObject(mapOf("access_token" to JsonPrimitive("access"),
                    "refresh_token" to JsonPrimitive("refresh"), "session_id" to JsonPrimitive(origin))))
                path == "/api/auth/logout" -> scope.json(JsonObject(emptyMap()))
                path == "/api/profiles/1" && request.method == HttpMethod.Delete -> {
                    stored -= "1"; selected = null
                    scope.json(JsonObject(emptyMap()))
                }
                else -> other.answer(scope, request)
            }
        }

        private suspend fun MockRequestHandleScope.save(profile: String, body: JsonObject): HttpResponseData {
            written += profile
            saving?.await()
            val held = stored.getValue(profile)
            return when {
                refusing -> json(JsonObject(mapOf("error" to JsonPrimitive("The server did not answer."))), HttpStatusCode.BadGateway)
                body.getValue("revision").jsonPrimitive.long != held.revision ->
                    json(JsonObject(mapOf("error" to JsonPrimitive("revision_conflict"))), HttpStatusCode.Conflict)
                else -> {
                    val saved = PreferencesSnapshot(held.revision + 1, Json.decodeFromJsonElement(body.getValue("preferences")))
                    stored[profile] = saved
                    json(Json.encodeToJsonElement(saved).jsonObject)
                }
            }
        }

        private fun MockRequestHandleScope.json(answer: JsonObject, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(answer.toString(), status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    class Viewer(ahead: Long = 0) : AutoCloseable {
        val clock = ControllerClock()
        val old = Host(OLD_SERVER, held(7, "fr", 480), held(7 + ahead, "de", 1080))
        val new = Host(NEW_SERVER, held(7 + ahead, "es", 720), held(7, "pt", null))
        val controller = ApplicationController(clock.scope, OutageStore(), startupRetryDelays = emptyList(),
            remoteFactory = { origin, store -> RemoteConnection(origin, store,
                clock.server { (if (origin == OLD_SERVER) old else new).answer(this, it) }, browserMode = false) },
            localFactory = { error("this device's own engine did not open") })
        val state get() = controller.state.value
        val shown get() = assertNotNull(state.preferences, "the settings of profile ${state.selectedProfile}")
        val inUse get() = (if (controller.connection?.origin == NEW_SERVER) new else old).stored.getValue(state.selectedProfile!!)

        private fun held(revision: Long, language: String, height: Int?) =
            PreferencesSnapshot(revision, ProfilePreferences(preferred_audio_language = language, max_quality_height = height))

        fun signIn(server: String) { controller.connect(server, "alex", "a long password"); clock.settle() }
        fun select(profile: String) { controller.selectProfile(profile); clock.settle() }
        fun refresh() { controller.requestQuiet(QuietWork.Refresh); clock.settle() }
        fun size(scale: Double) { controller.updatePreferences(shown.preferences.copy(subtitle_font_scale = scale), "Size"); clock.settle() }
        fun keepIntros() { controller.updatePreferences(shown.preferences.copy(skip_intros = false), skipIntrosRow); clock.settle() }

        init {
            controller.restore(); clock.settle()
            signIn(OLD_SERVER)
            assertEquals("1", state.selectedProfile)
            size(1.25)
        }

        fun changesOnlyTheProfileInUse(scale: Double = 1.75) {
            assertEquals(inUse, shown, "the settings of profile ${state.selectedProfile}")
            val others = (old.stored + new.stored.mapKeys { "new ${it.key}" }).filterValues { it !== inUse }
            val before = inUse
            size(scale)
            assertEquals(emptyMap(), state.mutations.entries, "the change was saved")
            assertEquals(PreferencesSnapshot(before.revision + 1, before.preferences.copy(subtitle_font_scale = scale)), inUse)
            assertEquals(inUse, shown)
            assertEquals(others, (old.stored + new.stored.mapKeys { "new ${it.key}" }).filterValues { it !== inUse }, "another profile was written")
        }

        override fun close() { controller.disconnect(); clock.close() }
    }

    enum class Way(val go: Viewer.() -> Unit) {
        AFinishedWrite({ }),
        SettingsReadAgain({ old.changeOnAnotherDevice("1"); controller.refreshPreferences(); clock.settle() }),
        HomeReadAgain({ old.changeOnAnotherDevice("1"); refresh() }),
        HomePulled({ old.changeOnAnotherDevice("1"); controller.refresh(); clock.settle() }),
        AnotherPagePulled({ controller.navigate(Screen.Movies); clock.settle(); old.changeOnAnotherDevice("1"); controller.refresh(); clock.settle() }),
        ChangesRead({ controller.connection!!.v4Supported = true; old.changeOnAnotherDevice("1"); refresh() }),
        ChangesReadWithTheLibrary({ controller.connection!!.v4Supported = true; old.libraryMoved = true; old.changeOnAnotherDevice("1"); refresh() }),
        ProfileSwitch({ select("2") }),
        ProfileSwitchAndBack({ select("2"); old.changeOnAnotherDevice("1"); select("1") }),
        ServerChangeAndBack({ controller.changeServer(); clock.settle(); old.changeOnAnotherDevice("1"); controller.returnToServer(); clock.settle() }),
        AnotherServer({ controller.changeServer(); clock.settle(); signIn(NEW_SERVER) }),
        SignOutAndIn({ controller.signOut(); clock.settle(); signIn(NEW_SERVER) }),
        ProfileDeleted({ controller.deleteSelectedProfile(""); clock.settle(); select("2") }),
    }

    class Case(val way: Way, val ahead: Long) { override fun toString() = "$way${if (ahead > 0) ", revisions differ" else ""}" }
    private val cases = Way.entries.flatMap { listOf(Case(it, 0), Case(it, 5)) }

    @Test @Each("cases") fun aChangeIsBuiltOnTheSettingsOfTheProfileInUse(case: Case) = Viewer(case.ahead).use {
        case.way.go(it)
        it.changesOnlyTheProfileInUse()
        it.changesOnlyTheProfileInUse(scale = 1.0)
    }

    enum class Leaving(val profile: String, val go: Viewer.() -> Unit) {
        ProfileSwitch("2", { controller.selectProfile("2") }),
        AnotherServer("1", { controller.changeServer(); clock.settle(); controller.connect(NEW_SERVER, "alex", "a long password") }),
        SignOutAndIn("1", { controller.signOut(); clock.pass(7.seconds); controller.connect(NEW_SERVER, "alex", "a long password") }),
    }
    private val leavings = Leaving.entries
    private val waitedFor = listOf(Leaving.ProfileSwitch, Leaving.AnotherServer)

    private fun Viewer.twoWritesOnTheirWay(): CompletableDeferred<Unit> {
        val saving = CompletableDeferred<Unit>()
        old.saving = saving
        size(1.5); keepIntros()
        assertEquals(listOf("1", "1"), old.written.snapshot(), "the second change waits for the first")
        return saving
    }

    private fun PreferencesSnapshot.withBoth() = PreferencesSnapshot(revision + 2, preferences.copy(subtitle_font_scale = 1.5, skip_intros = false))

    @Test @Each("waitedFor") fun writesOnTheirWayReachTheProfileTheyWereMadeFor(leaving: Leaving) = Viewer().use {
        val before = it.old.stored.toMap()
        val saving = it.twoWritesOnTheirWay()
        leaving.go(it); it.clock.settle()
        saving.complete(Unit); it.clock.settle()
        assertEquals(mapOf("1" to before.getValue("1").withBoth(), "2" to before.getValue("2")), it.old.stored)
        assertEquals(leaving.profile, it.state.selectedProfile)
        it.changesOnlyTheProfileInUse()
    }

    @Test @Each("leavings") fun writesThatTakeTooLongAreNeverSentToAnotherProfile(leaving: Leaving) = Viewer().use {
        val before = it.old.stored.toMap()
        val saving = it.twoWritesOnTheirWay()
        leaving.go(it); it.clock.pass(7.seconds)
        assertEquals(leaving.profile, it.state.selectedProfile)
        saving.complete(Unit); it.clock.settle()
        assertEquals(before - "1", it.old.stored - "1")
        assertEquals(setOf("1"), it.old.written.toSet())
        assertEquals(emptyList(), it.new.written.snapshot())
        it.changesOnlyTheProfileInUse()
    }

    @Test fun writesOnTheirWayDuringAServerChangeShowOnTheWayBack() = Viewer().use {
        val before = it.old.stored.getValue("1")
        val saving = it.twoWritesOnTheirWay()
        it.controller.changeServer(); it.clock.settle()
        saving.complete(Unit); it.clock.settle()
        assertEquals(before.withBoth(), it.old.stored.getValue("1"))
        it.controller.returnToServer()
        assertEquals(it.inUse, it.shown, "before anything is read again")
        it.changesOnlyTheProfileInUse()
    }

    @Test fun aWriteStillOnItsWayAfterComingBackStaysShown() = Viewer().use {
        val before = it.old.stored.getValue("1")
        val saving = it.twoWritesOnTheirWay()
        it.controller.changeServer(); it.clock.settle()
        it.controller.returnToServer(); it.clock.settle()
        assertEquals(before.withBoth().preferences, it.shown.preferences)
        saving.complete(Unit); it.clock.settle()
        assertEquals(before.withBoth(), it.old.stored.getValue("1"))
        it.changesOnlyTheProfileInUse()
    }

    @Test fun aWriteRefusedDuringAServerChangeIsNotShownOnTheWayBack() = Viewer().use {
        val saving = it.twoWritesOnTheirWay()
        it.controller.changeServer(); it.clock.settle()
        it.old.refusing = true
        saving.complete(Unit); it.clock.settle()
        it.old.refusing = false
        it.controller.returnToServer()
        assertEquals(it.inUse, it.shown, "before anything is read again")
        it.clock.settle()
        it.changesOnlyTheProfileInUse()
    }

    enum class Read(val go: Viewer.() -> Unit) {
        Home({ controller.requestQuiet(QuietWork.Refresh) }),
        HomePulled({ controller.refresh() }),
        Settings({ controller.refreshPreferences() }),
        Changes({ controller.connection!!.v4Supported = true; controller.requestQuiet(QuietWork.Refresh) }),
    }
    private val reads = Read.entries

    @Test @Each("reads") fun aReadDuringAWriteKeepsWhatTheViewerPressed(read: Read) = Viewer().use {
        val before = it.old.stored.getValue("1")
        val saving = it.twoWritesOnTheirWay()
        read.go(it); it.clock.settle()
        assertEquals(before.withBoth().preferences, it.shown.preferences)
        saving.complete(Unit); it.clock.settle()
        assertEquals(before.withBoth(), it.old.stored.getValue("1"))
        it.changesOnlyTheProfileInUse()
    }

    @Test @Each("reads") fun aReadThatIsOlderThanASavedChangeDoesNotUndoIt(read: Read) = Viewer().use {
        val reading = CompletableDeferred<Unit>()
        it.old.reading = reading
        read.go(it); it.clock.settle()
        it.size(1.5)
        it.old.reading = null
        reading.complete(Unit); it.clock.settle()
        assertEquals(1.5, it.shown.preferences.subtitle_font_scale)
        it.changesOnlyTheProfileInUse()
    }

    @Test fun withoutAnAccountEveryProfileKeepsItsOwnSettings() {
        val fixture = LocalSetupFixture()
        val controller = fixture.controller()
        val clock = fixture.clock
        try {
            fixture.native.engine.createProfile("other", "Other", null, null)
            controller.useLocal(fixture.path); clock.settle()
            val first = controller.state.value.profiles.first { it.id != "other" }.id
            fun kept(profile: String) = clock.act { fixture.local.profilePreferences(profile) }
            fun change(profile: String, row: String, edit: ProfilePreferences.() -> ProfilePreferences) {
                if (controller.state.value.selectedProfile != profile) { controller.selectProfile(profile); clock.settle() }
                controller.refreshPreferences(); clock.settle()
                assertEquals(kept(profile), controller.state.value.preferences, "the settings of $profile")
                controller.updatePreferences(controller.state.value.preferences!!.preferences.edit(), row); clock.settle()
                assertEquals(emptyMap(), controller.state.value.mutations.entries, "the change was saved")
                assertEquals(kept(profile), controller.state.value.preferences, "the settings of $profile")
            }
            change(first, "Size") { copy(subtitle_font_scale = 1.5) }
            change("other", skipIntrosRow) { copy(skip_intros = false) }
            controller.changeServer(); clock.settle(); controller.returnToServer(); clock.settle()
            change("other", "Size") { copy(subtitle_font_scale = 1.25) }
            change(first, "Size") { copy(subtitle_font_scale = 1.75) }
            assertEquals(1.75 to true, kept(first).preferences.let { it.subtitle_font_scale to it.skip_intros })
            assertEquals(1.25 to false, kept("other").preferences.let { it.subtitle_font_scale to it.skip_intros })
        } finally { fixture.close(controller) }
    }

    @Test fun settingsReachTheStateInOnePlace() {
        val root = File("src/commonMain/kotlin/org/viptv/app/state")
        assertTrue(root.isDirectory, "run from the composeApp module: ${root.absolutePath}")
        val sets = Regex("""(?<![\w.])(?:preferences|preferencesSaved) = """)
        val declares = Regex("""\b(?:val|var) (?:preferences|preferencesSaved)\b""")
        val found = root.walkTopDown().filter { it.extension == "kt" }
            .filter { file -> file.readLines().any { sets.containsMatchIn(it.replace(declares, "")) } }.map { it.name }.toSortedSet()
        assertEquals(sortedSetOf("ApplicationState.kt", "ControllerPlayback.kt", "ControllerPreferences.kt"), found,
            "settings are put into the state by withPreferences: it sets what the next write is built on as well")
    }
}
