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
    var previous = 0
    val seen = mutableSetOf<String>()
    LineupGaps(result.token("revision"), result.rows("gaps", 463).map { element ->
        val gap = element.record()
        val number = gap.number("number")
        if (number <= previous) invalid()
        previous = number
        LineupGap(number, gap.label("name"), gap.label("category"), gap.flag("conflict"),
            gap.rows("choices", 8).map { choice ->
                val row = choice.record()
                val id = row.token("id")
                if (!seen.add(id)) invalid()
                val evidence = when (row.text("evidence")) {
                    "name" -> MatchEvidence.Name
                    "alias" -> MatchEvidence.Alias
                    "platform" -> MatchEvidence.Platform
                    else -> invalid()
                }
                GapChoice(id, row.label("source"), row.label("stream"), evidence, row.flag("listing_now"))
            })
    })
}

private fun invalid(): Nothing = throw RemoteFailure(502, "Invalid lineup review.")
private fun JsonElement.record() = this as? JsonObject ?: invalid()
private fun JsonObject.rows(key: String, max: Int) = (this[key] as? JsonArray)?.takeIf { it.size <= max } ?: invalid()
private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()
private fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: invalid()
private fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: invalid()

private val opaque = Regex("[A-Za-z0-9_-]{1,128}")
private fun JsonObject.token(key: String) = text(key).takeIf(opaque::matches) ?: invalid()

private val unsafeLabel = Regex(
    """//|\\|@|\b(?:user(?:name)?|pass(?:word)?|pwd|token|secret|api[_-]?key|auth(?:orization)?|xtream)\s*[:=]""" +
        """|\bbearer\s+|\blocalhost\b|\b[\w-]+\.[a-z]{2,}\b|(?:\d{1,3}\.){3}\d{1,3}|(?:[a-f0-9]*:){3,}""",
    RegexOption.IGNORE_CASE,
)

private fun JsonObject.label(key: String): String {
    val value = text(key)
    if (value.length > 320 || value.isBlank() || unsafeLabel.containsMatchIn(value)) invalid()
    var points = 0
    var index = 0
    while (index < value.length) {
        val char = value[index++]
        if (++points > 160 || char.isISOControl() || char.category == CharCategory.FORMAT || char == '\u2028' || char == '\u2029') invalid()
        if (char.isLowSurrogate() || char.isHighSurrogate() && value.getOrNull(index++)?.isLowSurrogate() != true) invalid()
    }
    return value
}
