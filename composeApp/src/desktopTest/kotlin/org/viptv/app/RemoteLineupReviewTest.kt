package org.viptv.app

import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.*
import kotlin.test.*

class RemoteLineupReviewTest {
    @Test fun onlyTheBooleanCapabilityEnablesAReview() = ControllerClock().use { clock ->
        var response = "{}"
        val remote = RemoteConnection("https://watch.example", LineupReviewStore, clock.server { request ->
            assertEquals("/api/iptv/live/lineups", request.url.encodedPath)
            respond(response)
        })
        try {
            for (flag in listOf(null, "false", "null", "\"true\"", "1", "{}", "true")) {
                response = if (flag == null) "{}" else """{"gap_review":$flag}"""
                assertEquals(flag?.toBooleanStrictOrNull(), clock.act { remote.liveLineups() }.gapReview)
            }
        } finally {
            remote.close()
        }
    }

    @Test fun oneExplicitReadPreservesTheNumberOrderAndReasonForEverySource() = ControllerClock().use { clock ->
        val requests = EngineRequests<String>()
        val remote = RemoteConnection("https://watch.example", LineupReviewStore, clock.server { request ->
            requests += "${request.method.value} ${request.url.encodedPath} ${(request.body as TextContent).text}"
            respond(gapsJson(Harbour, Orchard, Lantern))
        })
        try {
            val snapshot = clock.act { remote.lineupGaps() }
            assertEquals(listOf("""POST $ReviewPath {"lineup_id":"US_Combined"}"""), requests.snapshot())
            assertEquals("snapshot_1", snapshot.revision)
            assertEquals(listOf(214, 215, 216), snapshot.gaps.map { it.number })
            val first = snapshot.gaps.first()
            assertEquals("Harbour News", first.name)
            assertEquals("Local", first.category)
            assertFalse(first.conflict)
            assertEquals(listOf(
                GapChoice("blue_1", "Blue", "Harbour News HD", MatchEvidence.Name, true),
                GapChoice("green-2", "Green", "HBR News", MatchEvidence.Alias, false),
            ), first.choices)
            assertTrue(snapshot.gaps[1].conflict)
            assertTrue(snapshot.gaps[2].choices.isEmpty())
        } finally {
            remote.close()
        }
    }

    @Test fun invalidOrAmbiguousSnapshotsCannotBecomeActionable() = ControllerClock().use { clock ->
        var response = gapsJson()
        val remote = RemoteConnection("https://watch.example", LineupReviewStore, clock.server { respond(response) })
        try {
            assertTrue(clock.act { remote.lineupGaps() }.gaps.isEmpty())
            fun bad(json: String) {
                response = json
                assertFailsWith<RemoteFailure> { clock.act { remote.lineupGaps() } }
            }
            val valid = gapsJson(Harbour)
            for ((field, invalid) in listOf(
                "US_Combined" to "other", "snapshot_1" to "", "blue_1" to "x".repeat(129),
                "green-2" to "blue_1", "blue_1" to "a/b", "Harbour News HD" to "a".repeat(161),
                "Local" to "   ", "Harbour News" to "https://invalid.example", "Green" to "invalid.example:8080",
                "Blue" to "192.0.2.1", "Blue" to "username=example", "Blue" to "xtream:45",
                "HBR News" to "Two\\nLines", "HBR News" to "Bidi\\u202E", "HBR News" to "Hidden\\u0000",
                "alias" to "fuzzy", "214" to "0", "214" to "\"214\"", "true" to "\"true\"",
                "false" to "null", "\"source\":\"Green\"," to "", "choices" to "options",
            )) bad(valid.replace(field, invalid))
            bad(gapsJson(Harbour, Harbour))
            bad(gapsJson(Orchard, Harbour))
            bad(gapsJson(*(1..464).map { Orchard.replace("215", it.toString()) }.toTypedArray()))
            bad(gapsJson(Harbour.replace("$Blue,$Green", (1..9).joinToString(",") { Blue.replace("blue_1", "s$it") })))
            response = gapsJson(Harbour.replace("alias", "platform").replace("Blue", "📺".repeat(160)))
            assertEquals(MatchEvidence.Platform, clock.act { remote.lineupGaps() }.gaps.single().choices.last().evidence)
        } finally {
            remote.close()
        }
    }

    @Test fun onlyTheReviewedChoicesAndTheMatchingUndoAreSentOnceWithTheCurrentSession() = ControllerClock().use { clock ->
        val writes = EngineRequests<String>()
        var refuse = true
        val remote = RemoteConnection("https://watch.example", LineupReviewStore, clock.server { request ->
            when (val path = request.url.encodedPath) {
                "/api/auth/me" -> respond("""{"csrf_token":"first"}""")
                "/api/auth/status" -> respond("""{"authenticated":true,"csrf_token":"second"}""")
                "/api/auth/refresh" -> respond("""{"csrf_token":"refreshed"}""")
                ReviewPath -> respond(gapsJson(Harbour, Orchard))
                else -> {
                    writes += "${request.method.value} $path ${request.headers["x-csrf-token"]} ${(request.body as TextContent).text}"
                    when {
                        refuse -> respond("{}", HttpStatusCode.Unauthorized)
                        path == "$ReviewPath/apply" -> respond("""{"added":1,"undo":"batch_1"}""")
                        path == "$ReviewPath/undo" -> respond("""{"removed":1}""")
                        else -> error("Unexpected endpoint")
                    }
                }
            }
        }, browserMode = true)
        try {
            clock.act {
                remote.identityCall()
                val snapshot = remote.lineupGaps()
                for (invalid in listOf(emptyMap(), mapOf(215 to "blue_1"), mapOf(214 to "unknown"))) {
                    assertFailsWith<IllegalArgumentException> { remote.addLineupGaps(snapshot, invalid) }
                }
                val choices = mapOf(214 to "green-2")
                assertEquals(401, assertFailsWith<RemoteFailure> { remote.addLineupGaps(snapshot, choices) }.status)
                refuse = false
                val batch = remote.addLineupGaps(snapshot, choices)
                assertEquals(1, batch.added)
                assertEquals(1, remote.undoLineupAddition(batch))
            }
            val add = """{"lineup_id":"US_Combined","revision":"snapshot_1","choices":[{"number":214,"id":"green-2"}]}"""
            assertEquals(listOf("POST $ReviewPath/apply first $add", "POST $ReviewPath/apply refreshed $add",
                """POST $ReviewPath/undo refreshed {"lineup_id":"US_Combined","undo":"batch_1"}"""), writes.snapshot())
        } finally {
            remote.close()
        }
    }

    @Test fun onlyTheTwoKnownPresetNamesCanContainDomainLikeSuffixes() = ControllerClock().use { clock ->
        val pets = Lantern.replace("216", "1515").replace("Lantern", "Pets.TV")
        val justice = Lantern.replace("216", "1013").replace("Lantern", "JusticeCentral.TV")
        var response = gapsJson(justice, pets)
        val remote = RemoteConnection("https://watch.example", LineupReviewStore, clock.server { respond(response) })
        try {
            assertEquals(listOf("JusticeCentral.TV", "Pets.TV"), clock.act { remote.lineupGaps() }.gaps.map { it.name })
            for (invalid in listOf(pets.replace("1515", "1013"), justice.replace("1013", "1515"),
                Harbour.replace("Blue", "Pets.TV"), Harbour.replace("HBR News", "JusticeCentral.TV"))) {
                response = gapsJson(invalid)
                assertFailsWith<RemoteFailure> { clock.act { remote.lineupGaps() } }
            }
        } finally {
            remote.close()
        }
    }

    @Test fun nativeTransportDoesNotSendASaveAgainWhenTheServerTimesOut() = runBlocking {
        val sent = EngineRequests<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(ReviewPath) { exchange ->
            exchange.use {
                it.requestBody.readBytes()
                sent += it.requestURI.path
                it.sendResponseHeaders(408, -1)
            }
        }
        server.start()
        try {
            platformClient().use { client ->
                for (path in listOf("$ReviewPath/apply", "$ReviewPath/undo")) {
                    val response = client.post("http://127.0.0.1:${server.address.port}$path") { setBody("{}") }
                    assertEquals(HttpStatusCode.RequestTimeout, response.status)
                }
            }
            assertEquals(listOf("$ReviewPath/apply", "$ReviewPath/undo"), sent.snapshot())
        } finally {
            server.stop(0)
        }
    }

    @Test fun addressFragmentsCannotSlipIntoAVisibleSourceOrStream() = ControllerClock().use { clock ->
        var response = gapsJson(Harbour)
        val remote = RemoteConnection("https://watch.example", LineupReviewStore, clock.server { respond(response) })
        try {
            for (label in listOf("relay:8080", "[::1]", "http:invalid", "user=example", "key=sample",
                "API Key: sample", "Login: viewer", "U: sample", "P a s s : sample", "data/field", "name%40host")) {
                response = gapsJson(Harbour.replace("Blue", label))
                assertFailsWith<RemoteFailure>(label) { clock.act { remote.lineupGaps() } }
                response = gapsJson(Harbour.replace("HBR News", label))
                assertFailsWith<RemoteFailure>(label) { clock.act { remote.lineupGaps() } }
            }
            for (label in listOf("US: Harbour News HD", "US:*Harbour News HD", "20/20", "US | Harbour News")) {
                response = gapsJson(Harbour.replace("HBR News", label))
                assertEquals(label, clock.act { remote.lineupGaps() }.gaps.single().choices.last().stream)
            }
        } finally {
            remote.close()
        }
    }

    @Test fun matchingDisplayLabelsWithDifferentIdsHideAllAmbiguousChoicesForThatNumber() = ControllerClock().use { clock ->
        val duplicate = Green.replace("green-2", "alternate").replace("Green", " blue ")
            .replace("HBR News", "Harbour   NEWS HD")
        val conflict = Harbour.replace("$Blue,$Green", "$Blue,$Green,$duplicate")
        val others = Harbour.replace("214", "217").replace("blue_1", "other-1").replace("green-2", "other-2")
        val remote = RemoteConnection("https://watch.example", LineupReviewStore, clock.server { respond(gapsJson(conflict, others)) })
        try {
            val snapshot = clock.act { remote.lineupGaps() }
            assertTrue(snapshot.gaps.first().conflict)
            assertEquals(listOf("green-2"), snapshot.gaps.first().choices.map { it.id })
            assertFalse(snapshot.offers(214, "blue_1"))
            assertFalse(snapshot.offers(214, "alternate"))
            assertEquals(listOf("other-1", "other-2"), snapshot.gaps.last().choices.map { it.id })
            assertFalse(snapshot.gaps.last().conflict)
        } finally {
            remote.close()
        }
    }
}
