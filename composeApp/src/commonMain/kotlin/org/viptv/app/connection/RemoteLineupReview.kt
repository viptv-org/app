package org.viptv.app.connection

import androidx.compose.runtime.Immutable
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.*

internal const val ReviewLineupId = "US_Combined"
internal const val MaxGapChoices = 50
private const val GapsPath = "/api/iptv/live/lineups/gaps"
internal const val AddLineupGapsPath = "$GapsPath/apply"
internal const val UndoLineupGapsPath = "$GapsPath/undo"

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
internal class LineupGaps(val revision: String, val gaps: List<LineupGap>) {
    fun offers(number: Int, id: String): Boolean =
        gaps.getOrNull(gaps.binarySearchBy(number) { it.number })?.choices?.any { it.id == id } == true
}

@Immutable
internal class LineupAddition(val added: Int, val undo: String)

internal suspend fun RemoteConnection.addLineupGaps(snapshot: LineupGaps, choices: Map<Int, String>): LineupAddition {
    require(choices.size in 1..MaxGapChoices && choices.all { (number, id) -> snapshot.offers(number, id) })
    val result = postOnce(AddLineupGapsPath, buildJsonObject {
        put("lineup_id", ReviewLineupId)
        put("revision", snapshot.revision)
        putJsonArray("choices") {
            choices.entries.sortedBy { it.key }.forEach { (number, id) ->
                addJsonObject {
                    put("number", number)
                    put("id", id)
                }
            }
        }
    }).record()
    val added = result.number("added")
    if (added != choices.size) invalid()
    return LineupAddition(added, result.token("undo"))
}

internal suspend fun RemoteConnection.undoLineupAddition(batch: LineupAddition): Int {
    val result = postOnce(UndoLineupGapsPath, buildJsonObject {
        put("lineup_id", ReviewLineupId)
        put("undo", batch.undo)
    }).record()
    return result.number("removed").takeIf { it == batch.added } ?: invalid()
}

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
        val choices = gap.rows("choices", 8).map { choice ->
            val row = choice.record()
            val id = row.token("id")
            if (!seen.add(id)) invalid()
            val evidence = when (row.text("evidence")) {
                "name" -> MatchEvidence.Name
                "alias" -> MatchEvidence.Alias
                "platform" -> MatchEvidence.Platform
                else -> invalid()
            }
            GapChoice(id, row.providerLabel("source"), row.providerLabel("stream"), evidence, row.flag("listing_now"))
        }
        val distinct = if (choices.size < 2) choices else choices.groupBy { it.source.labelKey() to it.stream.labelKey() }
            .values.mapNotNull { it.singleOrNull() }
        LineupGap(number, gap.station(number), gap.label("category"), gap.flag("conflict") || distinct.size != choices.size, distinct)
    })
}

private fun String.labelKey() = buildString {
    for (char in this@labelKey.trim()) {
        if (!char.isWhitespace()) append(char)
        else if (lastOrNull() != ' ') append(' ')
    }
}.lowercase()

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

private fun JsonObject.station(number: Int): String {
    val name = text("name")
    if (number == 1013 && name == "JusticeCentral.TV" || number == 1515 && name == "Pets.TV") return name
    return label("name")
}

private val privateWord = Regex(
    """(?:^|[^a-z0-9])(?:password|passwd|username|user|pwd|auth|authorization|token|bearer|secret|apikey|https?|ftp|localhost)(?:[^a-z0-9]|$)""" +
        """|(?:^|[^a-z0-9])(?:u|p|key)\s*:"""
)
private val privateMarkers = listOf("apikey", "username", "password", "passwd", "login:", "pass:", "token:", "secret:", "xtream:")

private fun JsonObject.providerLabel(key: String): String {
    val value = label(key)
    val lower = value.lowercase()
    if (lower.any { it in "?=%" } || "::" in lower || privateWord.containsMatchIn(lower)) invalid()
    val compact = lower.filterNot { it == ' ' || it == '_' || it == '-' }
    if (privateMarkers.any(compact::contains)) invalid()
    for (token in lower.removePrefix("us:*").split(' ')) {
        val word = token.trimEnd('.', ':')
        if ('.' in word || ':' in word || '/' in word && word != "20/20") invalid()
    }
    return value
}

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
