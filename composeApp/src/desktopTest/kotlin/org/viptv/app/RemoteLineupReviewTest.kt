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
}
