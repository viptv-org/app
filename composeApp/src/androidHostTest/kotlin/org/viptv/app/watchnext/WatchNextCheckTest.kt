package org.viptv.app.watchnext

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.viptv.app.EngineRequests
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.state.HomeScreenOwner
import org.viptv.app.state.ON_THIS_DEVICE
import org.viptv.engine.wire.ContinuationEntry
import org.viptv.engine.wire.ContinuationPage
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val HOUR = 60L * 60 * 1000

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class WatchNextCheckTest {
    private class SavedSignIn(@Volatile var token: String? = "token-1", @Volatile var server: String = "https://watch.example") : RemoteSessionStore {
        val writes = EngineRequests<String>()
        @Volatile var locked = false
        override suspend fun read(): SavedRemoteSession? {
            if (locked) throw IOException("the vault does not answer")
            return token?.let { SavedRemoteSession(server, it) }
        }
        override suspend fun save(session: SavedRemoteSession) { writes += "save" }
        override suspend fun clear() { writes += "clear" }
    }

    private class Asked(val address: String, val headers: String, val body: String) {
        val question: JsonObject = Json.parseToJsonElement(body).jsonObject
        val token = question.getValue("refresh_token").jsonPrimitive.content
        val known = question.getValue("known_revisions").jsonObject.mapValues { it.value.jsonPrimitive.content }
    }

    private lateinit var tv: WatchNextFixture
    private val mine = HomeScreenOwner("https://watch.example", "account", "1")
    private val signIn = SavedSignIn()
    private val asked = EngineRequests<Asked>()
    @Volatile private var inFront = false
    @Volatile private var server: suspend (Asked) -> Pair<Int, String> = { throw IOException("unreachable") }

    @Before fun start() { tv = WatchNextFixture() }
    @After fun stop() {
        assertTrue(signIn.writes.isEmpty(), "a check neither renews nor ends the sign-in")
        assertTrue(asked.all { it.address == "https://watch.example/api/v4/home-screen" }, "a check asks nothing else")
        tv.close()
    }

    private fun client() = HttpClient(MockEngine { request ->
        val question = Asked(request.url.toString(), request.headers.toString(), request.body.toByteArray().decodeToString())
        asked += question
        val (status, body) = server(question)
        respond(body, HttpStatusCode.fromValue(status), headersOf(HttpHeaders.ContentType, "application/json"))
    }) { configureTransport() }

    private suspend fun check(): Boolean = WatchNextCheck(tv.shelf, signIn, { inFront }) { origin ->
        RemoteConnection(origin, signIn, client(), browserMode = false)
    }.run()

    private fun published(vararg entries: ContinuationEntry, owner: HomeScreenOwner = mine) = tv.shelf.show(owner, watchNextTitles(entries.toList()))

    private fun titles(revision: Int, vararg entries: ContinuationEntry): Pair<Int, String> {
        val page = Json.encodeToString(ContinuationPage(tv.scopeOf("1"), 1, entries.toList(), null, true))
        return 200 to """{"row":"titles","revisions":{"library":"$revision","configuration":"1","addons":"a","policy":"0"},"continuation":$page}"""
    }

    private suspend fun answered(vararg entries: ContinuationEntry) {
        server = { titles(1, *entries) }
        assertTrue(check())
    }

    @Test fun theRowFollowsTheServerWhileTheAppIsClosed() = runBlocking {
        published(entry(movie("Film", 0.2), 20), entry(movie("Finished elsewhere"), 10))
        val kept = tv.provider.row("Film").contentKey()
        tv.provider.writes.clear()
        answered(entry(episode("New show", 2, 0.4), 40), entry(movie("Film", 0.2), 20))
        assertEquals(listOf("New show E2", "Film"), tv.provider.titles())
        assertEquals(kept, tv.provider.row("Film").contentKey())
        assertEquals(setOf("delete Finished elsewhere", "insert New show"), tv.provider.writes.toSet())
    }

    @Test fun anUnchangedRowIsAskedAboutWithItsRevisionsAndNotWritten() = runBlocking {
        published(entry(movie("Film"), 20))
        answered(entry(movie("Film"), 20))
        assertEquals(emptyMap(), asked.last().known, "the app's own row has no revisions yet")
        tv.provider.writes.clear()
        server = { 200 to """{"row":"unchanged"}""" }
        repeat(2) {
            check()
            assertEquals(mapOf("library" to "1", "configuration" to "1", "addons" to "a", "policy" to "0"), asked.last().known)
        }
        assertEquals(listOf("Film"), tv.provider.titles())
        assertTrue(tv.provider.writes.isEmpty(), "${tv.provider.writes}")
    }

    @Test fun aProfileThatMayNotBeShownIsClearedAtOnce() = runBlocking {
        published(entry(movie("Film"), 20))
        val card = tv.provider.row("Film").contentKey()
        server = { 200 to """{"row":"clear"}""" }
        check()
        assertEquals(emptyList(), tv.provider.all())
        assertNull(tv.shelf.find(card))
        check()
        assertEquals(1, asked.size, "there is no row left to ask about")
    }

    @Test fun aServerWithoutTheRequestLeavesTheRowAsItIs() = runBlocking {
        published(entry(movie("Film"), 20))
        for (status in listOf(404, 405)) repeat(4) {
            server = { status to """{"error":"Not found"}""" }
            check()
            tv.time += 24 * HOUR
            server = { throw IOException("unreachable") }
            check()
            tv.time += 24 * HOUR
            assertEquals(listOf("Film"), tv.provider.titles(), "$status")
        }
    }

    @Test fun aServerRolledBackToOneWithoutTheRequestLeavesTheRowToo() = runBlocking {
        published(entry(movie("Film"), 20))
        answered(entry(movie("Film"), 20))
        server = { 404 to "" }
        check()
        tv.time += 72 * HOUR
        server = { throw IOException("unreachable") }
        check()
        assertEquals(listOf("Film"), tv.provider.titles())
    }

    @Test fun withoutAnAnswerTheRowStaysForADayAndIsBackWithTheNextOne() = runBlocking {
        published(entry(movie("Film"), 20))
        answered(entry(movie("Film"), 20))
        val failures = listOf<suspend (Asked) -> Pair<Int, String>>({ throw IOException("unreachable") }, { 502 to "" }, { 429 to """{"error_code":"rate_limited"}""" },
            { 200 to "<html>" }, { 200 to """{"row":"something new"}""" })
        for (failure in failures) {
            server = failure
            tv.time += 24 * HOUR - 1
            check()
            assertEquals(listOf("Film"), tv.provider.titles(), "a day less a moment")
            tv.time += 1
            check()
            assertEquals(emptyList(), tv.provider.all(), "a day")
            tv.time += 6 * HOUR
            answered(entry(movie("Film"), 20))
            assertEquals(emptyMap(), asked.last().known, "an empty row can't be unchanged")
            assertEquals(listOf("Film"), tv.provider.titles())
        }
    }

    @Test fun aVaultThatDoesNotAnswerIsNoSignOut() = runBlocking {
        published(entry(movie("Film"), 20))
        answered(entry(movie("Film"), 20))
        signIn.locked = true
        check()
        assertEquals(listOf("Film"), tv.provider.titles())
        tv.time += 24 * HOUR
        check()
        assertEquals(emptyList(), tv.provider.all())
    }

    @Test fun aClockThatJumpsBackStartsTheDayAgain() = runBlocking {
        published(entry(movie("Film"), 20))
        answered(entry(movie("Film"), 20))
        server = { throw IOException("unreachable") }
        tv.time -= 1_000 * HOUR
        check()
        tv.time += 23 * HOUR
        check()
        assertEquals(listOf("Film"), tv.provider.titles())
        tv.time += 1 * HOUR
        check()
        assertEquals(emptyList(), tv.provider.all())
    }

    @Test fun aTokenTheAppRenewedMeanwhileIsReadAgain() = runBlocking {
        published(entry(movie("Film"), 20))
        server = { question ->
            if (question.token == "token-1") { signIn.token = "token-2"; 401 to """{"error_code":"unauthorized"}""" }
            else titles(1, entry(movie("Other"), 30))
        }
        check()
        assertEquals(listOf("token-1", "token-2"), asked.map { it.token })
        assertEquals(listOf("Other"), tv.provider.titles())
    }

    @Test fun aSessionThatIsGoneClearsTheRowAfterTheSecondRefusal() = runBlocking {
        published(entry(movie("Film"), 20))
        server = { 401 to """{"error_code":"unauthorized"}""" }
        check()
        assertEquals(2, asked.size)
        assertEquals(emptyList(), tv.provider.all())
    }

    @Test fun signedOutOrMovedToAnotherServerClearsWithoutAsking() = runBlocking {
        for (left in listOf<() -> Unit>({ signIn.token = null }, { signIn.token = "token-1"; signIn.server = "https://other.example" })) {
            published(entry(movie("Film"), 20))
            left()
            check()
            assertEquals(emptyList(), tv.provider.all())
        }
        assertTrue(asked.isEmpty())
    }

    @Test fun theTokenIsInTheBodyAndNowhereElse() = runBlocking {
        published(entry(movie("Film"), 20))
        answered(entry(movie("Film"), 20))
        val sent = asked.single()
        assertEquals("token-1", sent.token)
        assertEquals("1", sent.question.getValue("profile").jsonPrimitive.content)
        assertFalse("token-1" in sent.address)
        assertFalse("token-1" in sent.headers || HttpHeaders.Authorization in sent.headers, sent.headers)
    }

    @Test fun nothingIsAskedOrWrittenWhileTheAppIsInFront() = runBlocking {
        published(entry(movie("Film"), 20))
        inFront = true
        assertFalse(check())
        assertTrue(asked.isEmpty())
        inFront = false
        server = { inFront = true; 200 to """{"row":"clear"}""" }
        assertFalse(check())
        assertEquals(listOf("Film"), tv.provider.titles(), "the app was opened during the question")
    }

    @Test fun anAnswerOlderThanTheAppsOwnRowIsDropped() = runBlocking {
        published(entry(movie("Film"), 20))
        server = {
            tv.time += 1
            published(entry(movie("Watched just now"), 50))
            titles(1, entry(movie("Film"), 20))
        }
        check()
        assertEquals(listOf("Watched just now"), tv.provider.titles())
        server = { published(entry(movie("Theirs"), 60), owner = mine.copy(profile = "2")); 200 to """{"row":"clear"}""" }
        check()
        assertEquals(listOf("Theirs"), tv.provider.titles())
    }

    @Test fun aRemovedCardStaysAwayUntilItIsWatchedAgain() = runBlocking {
        published(entry(movie("Film"), 20), entry(movie("Other"), 10))
        tv.provider.userRemoves("Film")
        answered(entry(movie("Film"), 20), entry(movie("Other"), 10))
        assertEquals(listOf("Other"), tv.provider.titles())
        answered(entry(movie("Film", 0.7), 60), entry(movie("Other"), 10))
        assertEquals(listOf("Film", "Other"), tv.provider.titles())
    }

    @Test fun aRowOfThisDeviceHasNoServerToAsk() = runBlocking {
        published(entry(movie("Local film"), 20), owner = mine.copy(server = ON_THIS_DEVICE))
        assertTrue(check())
        assertTrue(asked.isEmpty())
        assertEquals(listOf("Local film"), tv.provider.titles())
    }

    @Test fun atMostOneHomeRowOfTitlesIsPublished() = runBlocking {
        published(entry(movie("Film"), 20))
        answered(*(1..24).map { entry(movie("Film $it"), 100L - it) }.toTypedArray())
        assertEquals((1..12).map { "Film $it" }, tv.provider.titles())
    }
}
