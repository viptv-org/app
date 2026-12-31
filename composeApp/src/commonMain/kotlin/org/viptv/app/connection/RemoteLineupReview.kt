package org.viptv.app.connection

import androidx.compose.runtime.Immutable
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.*

internal const val ReviewLineupId = "US_Combined"
private const val GapsPath = "/api/iptv/live/lineups/gaps"

internal enum class MatchEvidence { Name, Alias, Platform }

@Immutable
internal data class GapChoice(
    val id: String,
    val source: String,
    val stream: String,
    val evidence: MatchEvidence,
    val listingNow: Boolean,
) {
    override fun toString() = "GapChoice(redacted)"
}

@Immutable
internal class LineupGap(
    val number: Int,
    val name: String,
    val category: String,
    val conflict: Boolean,
    val choices: List<GapChoice>,
)

@Immutable
internal class LineupGaps(val revision: String, val gaps: List<LineupGap>)

internal suspend fun RemoteConnection.lineupGaps(): LineupGaps = runWorker {
    val result = call(GapsPath, HttpMethod.Post, buildJsonObject { put("lineup_id", ReviewLineupId) }).record()
    if (result.text("lineup_id") != ReviewLineupId) invalid()
    LineupGaps(result.text("revision"), result.rows("gaps").map { element ->
        val gap = element.record()
        LineupGap(gap.number("number"), gap.text("name"), gap.text("category"), gap.flag("conflict"),
            gap.rows("choices").map { choice ->
                val row = choice.record()
                val evidence = when (row.text("evidence")) {
                    "name" -> MatchEvidence.Name
                    "alias" -> MatchEvidence.Alias
                    "platform" -> MatchEvidence.Platform
                    else -> invalid()
                }
                GapChoice(row.text("id"), row.text("source"), row.text("stream"), evidence, row.flag("listing_now"))
            })
    })
}

private fun invalid(): Nothing = throw RemoteFailure(502, "Invalid lineup review.")
private fun JsonElement.record() = this as? JsonObject ?: invalid()
private fun JsonObject.rows(key: String) = this[key] as? JsonArray ?: invalid()
private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()
private fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: invalid()
private fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: invalid()
