package org.viptv.app

import kotlin.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.engine.wire.SourceCandidate

class SourceReuseResponseTest {
    @Test fun readyReuseDoesNotRequirePerfectSoftPreferencesAndUnknownIdsAreIgnored() {
        val rows = listOf(SourceCandidate("eligible", "provider", "Source"))
        val response = Json.parseToJsonElement("""{"streams":[{"id":"eligible"}],"source_reuse_supported":true,"source_reuse_ids":["expired","eligible"],"source_reuse_ready":true,"best_match_fully_matches":false,"automatic_source_ids":["eligible"]}""").jsonObject
        val ranked = rankedSourcesResponse(response, rows)
        assertTrue(ranked.reuseReady)
        assertFalse(ranked.bestMatchFullyMatches)
        assertEquals(listOf("eligible"), ranked.reuseIds)
        assertEquals(listOf("eligible"), ranked.automaticIds)
    }

    @Test fun absentCapabilityNeverClaimsReuseSupport() {
        val rows = listOf(SourceCandidate("a", "provider", "Source"))
        val ranked = rankedSourcesResponse(Json.parseToJsonElement("""{"streams":[{"id":"a"}]}""").jsonObject, rows)
        assertFalse(ranked.reuseSupported)
        assertFalse(ranked.reuseReady)
    }
    @Test fun largeDiscoveriesAskCoreToRankTheShortlistWithinItsRequestLimit() = kotlinx.coroutines.runBlocking {
        val calls = mutableListOf<Int>()
        val rows = (1..300).map { SourceCandidate(it.toString(), "provider", "Source $it") }
        val result = rankSourcesBatched(rows) { batch ->
            calls += batch.size
            val sorted = batch.sortedByDescending { it.id.toInt() }
            RankedSources(sorted, SourceGroups.of(sorted.take(5).map { it.id }, sorted.first().id),
                reuseSupported = true, reuseIds = sorted.take(3).map { it.id }, reuseReady = true,
                automaticIds = sorted.map { it.id })
        }
        assertTrue(calls.all { it <= SOURCE_RANKING_BATCH_SIZE })
        assertEquals("300", result.groups.bestMatchId)
        assertEquals("300", result.reuseIds.first())
        assertEquals(300, result.rows.size)
    }

    @Test fun sourcePageReadyAndOrderedStartCandidatesMatchTvWebContract() {
        val other = SourceCandidate("other-4k", "addon:other", "Other 4K", quality_height = 2160)
        val preferred = SourceCandidate("pref-1080", "vsources:1", "VidLink 1080p", quality_height = 1080)
        val rows = listOf(other, preferred)

        // When source_reuse_ready is omitted (legacy server), preferredOnly requires both source_reuse_preferred and source_reuse_fully_matches.
        val legacyNonPreferred = rankedSourcesResponse(
            Json.parseToJsonElement("""{"streams":[{"id":"other-4k"},{"id":"pref-1080"}],"source_reuse_supported":true,"source_reuse_ids":["pref-1080","other-4k"],"source_reuse_preferred":false,"source_reuse_fully_matches":true,"automatic_source_ids":["other-4k","pref-1080"]}""").jsonObject,
            rows,
        )
        assertFalse(legacyNonPreferred.sourcePageReady(memory = true, preferredOnly = true))
        assertTrue(legacyNonPreferred.sourcePageReady(memory = true, preferredOnly = false))
        // Server reuse_ids order must win over general ranked.rows order.
        assertEquals(listOf("pref-1080", "other-4k"), legacyNonPreferred.orderedStartCandidates(memory = true).map { it.id })

        val legacyPreferred = rankedSourcesResponse(
            Json.parseToJsonElement("""{"streams":[{"id":"other-4k"},{"id":"pref-1080"}],"source_reuse_supported":true,"source_reuse_ids":["pref-1080","other-4k"],"source_reuse_preferred":true,"source_reuse_fully_matches":true}""").jsonObject,
            rows,
        )
        assertTrue(legacyPreferred.sourcePageReady(memory = true, preferredOnly = true))

        // Explicit source_reuse_ready=false stays unready even if preferred+fully_matches are true.
        val serverNotReady = rankedSourcesResponse(
            Json.parseToJsonElement("""{"streams":[{"id":"pref-1080"}],"source_reuse_supported":true,"source_reuse_ids":["pref-1080"],"source_reuse_ready":false,"source_reuse_preferred":true,"source_reuse_fully_matches":true}""").jsonObject,
            listOf(preferred),
        )
        assertFalse(serverNotReady.sourcePageReady(memory = true, preferredOnly = true))
        assertFalse(serverNotReady.sourcePageReady(memory = true, preferredOnly = false))
    }

}
