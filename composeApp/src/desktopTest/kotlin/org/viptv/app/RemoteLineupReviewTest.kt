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
        val remote = RemoteConnection("https://watch.example", client = clock.server { request ->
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
}
