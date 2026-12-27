package org.viptv.app.state

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Test
import org.viptv.app.RecordedList
import org.viptv.app.awaitState
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.downloads.DOWNLOAD_PROBE_VERSION
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadProbe
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadRequest
import org.viptv.app.downloads.DownloadSettings
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.DownloadSubtitle
import org.viptv.app.downloads.DownloadTrack
import org.viptv.app.downloads.DownloadUnavailable
import org.viptv.app.downloads.MatroskaFile
import org.viptv.app.downloads.ProbedTracks
import org.viptv.app.downloads.downloadId
import org.viptv.app.downloads.missingSubtitles
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadSourceCheckTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val episode = Card(MediaIdentity("tt1:1:1", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, 1)),
        provider_id = "catalog", title = "Episode 1", badges = emptyList(), parent_identity = MediaIdentity("tt1", "series", emptyList()))
    private val record = DownloadRecord(downloadId("12", episode), "12", episode, addedAtMillis = 1)
    private val admitted = RecordedList<String>()
    @Volatile private var subtitles: String? = """[]"""
    @Volatile private var languages = emptyMap<String, String?>()
    private val saved = record.copy(state = DownloadState.Completed, source = source("a"), probeVersion = DOWNLOAD_PROBE_VERSION, subtitlesListed = true,
        unchecked = true, tracks = listOf(DownloadTrack("audio", "jpn", null, true), DownloadTrack("subtitle", "chi", null, true)))
    private val lookups = RecordedList<DownloadRecord?>()
    @Volatile private var unfinishedLookups = 0
    @Volatile private var anotherFails = false
    @Volatile private var content = HttpStatusCode.OK
    @Volatile private var engine: DownloadEngine? = null

    private val client = HttpClient(MockEngine { request ->
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val path = request.url.encodedPath
        val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
        val names = languages.keys
        when {
            path == "/api/streams" -> respond("""{"done":true,"streams":[${names.joinToString(",") {
                """{"id":"$it","name":"Show $it","source_addon_id":"addon","quality_height":1080,"delivery":"direct","source_fingerprint":"fp-$it","source_binge_group":"group-$it"}""" }}]}""",
                HttpStatusCode.OK, json)
            path.endsWith("/source-ranking") -> respond("""{"streams":[${names.joinToString(",") { """{"id":"$it"}""" }}]}""", HttpStatusCode.OK, json)
            path.startsWith("/api/subtitles") -> {
                lookups += engine?.record(record.id)
                val listed = subtitles.takeIf { lookups.size > unfinishedLookups }
                val states = listOfNotNull(if (listed == null) "Failed" else "Ready", "Failed".takeIf { anotherFails })
                val providers = states.mapIndexed { index, state -> """{"provider_id":"addon:$index","state":"$state"}""" }
                respond("""{"scope":{"connection_id":"c","account_id":"1","profile_id":"12","revision":1},"providers":$providers,"candidates":${listed ?: "[]"},"complete":true}""",
                    HttpStatusCode.OK, json)
            }
            path.startsWith("/api/subtitle-content") -> respond("{}", content, json)
            path == "/api/playback" -> {
                val id = Json.parseToJsonElement(body).jsonObject.getValue("stream_id").jsonPrimitive.content
                admitted += id
                respond("""{"purpose":"download","status":"ready","delivery":{"kind":"direct","url":"https://cdn.test/$id","headers":{},"format":"original","size":42}}""", HttpStatusCode.OK, json)
            }
            request.url.host == "cdn.test" -> {
                val language = languages.getValue(path.removePrefix("/"))
                val file = if (language == UNREADABLE) ByteArray(90_000)
                    else MatroskaFile.of(DownloadTrack("audio", "jpn", null, true), DownloadTrack("subtitle", language, null, true), media = 90_000)
                val range = request.headers[HttpHeaders.Range] ?: return@MockEngine respond(file)
                val (from, to) = range.removePrefix("bytes=").split('-').map { it.toInt() }
                respond(file.copyOfRange(minOf(from, file.size), minOf(to + 1, file.size)), HttpStatusCode.PartialContent)
            }
            else -> respond("{}", HttpStatusCode.OK, json)
        }
    }) { configureTransport() }
    private val english = PreferencesSnapshot(preferences =
        ProfilePreferences(preferred_audio_language = "en", preferred_subtitle_language = "en", subtitle_mode = "foreign"))
    private val app = signedIn(DownloadEngine(NoFiles, client, MutableStateFlow(DownloadNetwork.None), scope), english)

    @After fun close() = scope.cancel()

    @Test fun sourcesWithOnlyOtherSubtitlesAreSkippedBeforeTheDownload() = runBlocking<Unit> {
        app.rememberStartedSource("12", episode, source("a"))
        assertNotNull(app.seriesMemoryOf("12", episode))
        val found = resolve("a" to "chi", "b" to "fre", "c" to "eng", "d" to "eng")
        assertEquals("c", found.source.id)
        assertEquals("https://cdn.test/c", found.url)
        assertEquals(listOf("a", "b"), found.unfit.map { it.id })
        assertEquals(listOf("a", "b", "c"), admitted.toList())
        assertNull(app.seriesMemoryOf("12", episode), "a release that can't be followed is forgotten")
    }

    @Test fun whenEverySourceFailsTheBestOneIsUsed() = runBlocking<Unit> {
        val found = resolve("a" to "chi", "b" to "fre")
        assertEquals("a", found.source.id)
        assertEquals(listOf("b"), found.unfit.map { it.id })
    }

    @Test fun theFourthSourceIsUsedWithoutAnotherCheck() = runBlocking<Unit> {
        assertEquals("d", resolve("a" to "chi", "b" to "chi", "c" to "chi", "d" to "chi", "e" to "eng").source.id)
        assertEquals(listOf("a", "b", "c", "d"), admitted.toList())
    }

    @Test fun addOnSubtitlesInTheWantedLanguageKeepTheBestSource() = runBlocking<Unit> {
        subtitles = ENGLISH_ADD_ON
        assertEquals("a", resolve("a" to "chi", "b" to "eng").source.id)
        assertEquals(listOf("a"), admitted.toList())
    }

    @Test fun anythingUnknownKeepsTheBestSource() = runBlocking<Unit> {
        assertEquals("a", resolve("a" to UNREADABLE, "b" to "eng").source.id)
        assertEquals("a", resolve("a" to null, "b" to "eng").source.id)
        subtitles = null
        assertEquals("a", resolve("a" to "chi", "b" to "eng").source.id)
    }

    @Test fun nothingIsSkippedBeforeThePreferencesAreKnown() = runBlocking<Unit> {
        app.mutable.value = app.mutable.value.copy(preferences = null)
        assertEquals("a", resolve("a" to "chi", "b" to "eng").source.id)
    }

    @Test fun addOnSubtitlesWaitForThePreferences() {
        assertTrue(RemoteDownloadSubtitles(app).accepts("12"))
        app.mutable.value = app.mutable.value.copy(preferences = null)
        assertFalse(RemoteDownloadSubtitles(app).accepts("12"))
    }

    @Test fun addOnSubtitlesAreLookedUpWhenThePreferencesArrive() = runBlocking<Unit> {
        subtitles = ENGLISH_ADD_ON
        val turns = StandardTestDispatcher()
        val engine = savedDownload(scope + turns)
        val waiting = signedIn(engine, preferences = null, scope + turns)
        turns.scheduler.runCurrent()
        waiting.updateState { it.copy(preferences = english) }
        awaitState(what = "the add-on subtitle stored") {
            turns.scheduler.runCurrent()
            engine.record(record.id)!!.subtitles.map { it.language } == listOf("eng")
        }
        scope.cancel()
        turns.scheduler.runCurrent()
    }

    @Test fun anAddOnThatFailedHasNotAnswered() = runBlocking<Unit> {
        assertEquals(0 to true, fetchSubtitles())
        subtitles = null
        assertEquals(0 to false, fetchSubtitles())
    }

    @Test fun anAddOnThatFailedNextToOneThatAnswered() = runBlocking<Unit> {
        anotherFails = true
        assertEquals(0 to false, fetchSubtitles())
        subtitles = ENGLISH_ADD_ON.replace("eng", "fre")
        assertEquals(0 to false, fetchSubtitles())
        subtitles = ENGLISH_ADD_ON
        assertEquals(1 to true, fetchSubtitles())
        assertEquals("a", resolve("a" to "chi", "b" to "eng").source.id)
    }

    @Test fun aSubtitleFileThatCannotBeLoadedIsNotAnAnswer() = runBlocking<Unit> {
        subtitles = ENGLISH_ADD_ON
        content = HttpStatusCode.BadGateway
        assertEquals(0 to false, fetchSubtitles())
    }

    @Test fun aSavedSubtitleIsNotLoadedAgain() = runBlocking<Unit> {
        subtitles = ENGLISH_ADD_ON
        val kept = record.copy(subtitles = listOf(DownloadSubtitle("earlier", "os", "eng", "English", "kept.sub")))
        assertEquals(0 to true, fetchSubtitles(kept))
    }

    @Test fun afterTheWaitAnAddOnWithoutAnAnswerCountsAsEmpty() = runBlocking<Unit> {
        subtitles = null
        assertEquals("a", resolve("a" to "chi", "b" to "eng").source.id)
        assertEquals("b", resolve("a" to "chi", "b" to "eng", record = record.copy(subtitlesUnanswered = true)).source.id)
        signedIn(savedDownload(saved = saved.copy(subtitlesUnanswered = true, unchecked = false)), english).let { controller ->
            val replacement = record.copy(id = "${record.id}#1", replaces = record.id, revision = 1)
            assertEquals("b", RemoteDownloadResolver(controller).resolve(replacement, DownloadSettings()).source.id)
        }
    }

    @Test fun aFullAnswerAfterAnUnfinishedLookupStoresTheSubtitles() = runBlocking<Unit> {
        subtitles = ENGLISH_ADD_ON
        val engine = askedAgainAfterAnUnfinishedLookup()
        awaitState(what = "the file accepted") { !engine.record(record.id)!!.unchecked }
        val done = engine.record(record.id)!!
        assertEquals(listOf("eng"), done.subtitles.map { it.language })
        assertNull(message(done))
        assertEquals(0, done.replacements)
    }

    @Test fun aDownloadThatPassesItsCheckIsNotTheSeriesSource() = runBlocking<Unit> {
        languages = mapOf("a" to "eng")
        val probe = object : DownloadProbe {
            override suspend fun tracks(path: String) = ProbedTracks(
                listOf(DownloadTrack("audio", "jpn", null, true), DownloadTrack("subtitle", "eng", null, true)), subtitlesListed = true)
            override fun durationMillis(path: String) = 1_440_000L
        }
        val engine = DownloadEngine(WritableFiles(), client, MutableStateFlow(DownloadNetwork.Unmetered), scope, probe = probe)
        val controller = signedIn(engine, english)
        val second = episode.copy(MediaIdentity("tt1:1:2", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, 2)))
        engine.enqueue(listOf(episode, second).map { DownloadRequest("12", it, "Show") })
        awaitState(what = "both files accepted") { engine.records().let { all -> all.size == 2 && all.all { it.state == DownloadState.Completed && !it.unchecked } } }
        assertEquals(listOf("a", "a"), engine.records().map { it.source?.id })
        assertNull(controller.seriesMemoryOf("12", episode))
    }

    @Test fun onlyAFullAnswerShowsTheMessageAndStartsAReplacement() = runBlocking<Unit> {
        val engine = askedAgainAfterAnUnfinishedLookup()
        awaitState(what = "a replacement started") { engine.record(record.id)!!.replacements >= 1 }
        val done = engine.record(record.id)!!
        assertEquals("en", message(done))
        assertTrue(done.subtitles.isEmpty())
    }

    @Test fun aReleaseThePersonPickedIsNotSkipped() = runBlocking<Unit> {
        assertEquals("a", resolve("a" to "chi", "b" to "eng", record = record.copy(release = source("a"))).source.id)
    }

    @Test fun aStartedDownloadKeepsItsSource() = runBlocking<Unit> {
        assertEquals("b", resolve("a" to "eng", "b" to "chi", record = record.copy(source = source("b"), bytesDone = 5)).source.id)
    }

    @Test fun aSourceAlreadyKnownToFailComesLastAndIsNotCheckedAgain() = runBlocking<Unit> {
        assertEquals("b", resolve("a" to "chi", "b" to "eng", record = record.copy(unfit = listOf(source("a")))).source.id)
        assertEquals("a", resolve("a" to "chi", record = record.copy(unfit = listOf(source("a")))).source.id)
    }

    @Test fun aReplacementIsNeverASourceThatFails() = runBlocking<Unit> {
        val replacement = record.copy(id = "${record.id}#1", replaces = record.id, revision = 1, unfit = listOf(source("a")))
        assertEquals("c", resolve("a" to "chi", "b" to "fre", "c" to "eng", record = replacement).source.id)
        assertFailsWith<DownloadUnavailable> { resolve("a" to "chi", "b" to "fre", record = replacement) }
    }

    private suspend fun resolve(vararg listed: Pair<String, String?>, record: DownloadRecord = this.record) =
        RemoteDownloadResolver(app).also { languages = linkedMapOf(*listed) }.resolve(record, DownloadSettings())

    private suspend fun fetchSubtitles(record: DownloadRecord = this.record) = RemoteDownloadSubtitles(app).fetch(record).let { it.files.size to it.complete }

    private fun source(id: String) = SourceCandidate(id, "addon", "Show $id", quality_height = 1080, delivery = "direct",
        source_fingerprint = "fp-$id", binge_group = "group-$id")

    private suspend fun askedAgainAfterAnUnfinishedLookup(): DownloadEngine {
        unfinishedLookups = 1
        val engine = savedDownload()
        signedIn(engine, english)
        awaitState(what = "a second lookup") { engine.wakeUp(); lookups.size >= 2 }
        val between = lookups.snapshot()[1]!!
        assertFalse(between.subtitlesFetched)
        assertTrue(between.unchecked && between.subtitles.isEmpty())
        assertNull(message(between))
        assertEquals(0, between.replacements)
        return engine
    }

    private fun message(record: DownloadRecord) = missingSubtitles(record.item(DownloadSettings()), english.preferences)

    private fun savedDownload(owner: CoroutineScope = scope, saved: DownloadRecord = this.saved) = DownloadEngine(SavedFiles(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(saved)))),
        client, MutableStateFlow(DownloadNetwork.Unmetered), owner, subtitlePauses = listOf(10)).also { engine = it }

    private fun signedIn(engine: DownloadEngine, preferences: PreferencesSnapshot?, owner: CoroutineScope = scope) =
        ApplicationController(owner, store, downloads = engine).also {
            it.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
            it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12", preferences = preferences)
        }

    private class SavedFiles(private val book: String) : DownloadFiles by NoFiles {
        override fun write(name: String, bytes: ByteArray) = Unit
        override fun readBook() = book
    }

    private class WritableFiles : DownloadFiles by NoFiles {
        private val sizes = ConcurrentHashMap<String, Long>()
        override fun size(name: String) = sizes[name] ?: 0L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(buffer: ByteArray, length: Int) { sizes.merge(name, length.toLong(), Long::plus) }
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) { sizes[name] = bytes.size.toLong() }
        override fun delete(name: String) { sizes.remove(name) }
    }

    private object NoFiles : DownloadFiles {
        override fun size(name: String) = 0L
        override fun open(name: String, append: Boolean): DownloadSink = error("nothing is saved")
        override fun write(name: String, bytes: ByteArray) = error("nothing is saved")
        override fun read(name: String): ByteArray? = null
        override fun delete(name: String) = Unit
        override fun path(name: String) = name
        override fun freeBytes() = Long.MAX_VALUE
        override fun readBook(): String? = null
        override fun writeBook(text: String) = Unit
    }

    private companion object {
        const val UNREADABLE = "unreadable"
        const val ENGLISH_ADD_ON = """[{"id":"s","provider_id":"os","language":"eng","label":"English"}]"""
    }
}
