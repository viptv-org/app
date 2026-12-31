package org.viptv.app

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.*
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
                assertEquals(flag == "true", clock.act { remote.liveLineups() }.gapReview)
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
}
