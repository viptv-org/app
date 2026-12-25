package org.viptv.app.features.search

import org.viptv.engine.wire.Card
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.app.connection.SearchResultRow

internal data class SearchGroup(val id: String, val label: String, val cards: List<Card>, val message: String? = null, val failed: Boolean = false)
internal val searchFilterOptions = listOf("All", "Movies", "Series", "Anime", "Channels")

private data class ParsedSearchRowId(val connectionId: String?, val kind: String, val catalogId: String? = null, val localEngine: Boolean = false)

private val knownSearchKinds = setOf("movie", "movies", "series", "show", "shows", "tvshow", "tvshows", "anime", "channel", "channels", "tv", "live", "vod")

private fun parseSearchRowId(id: String): ParsedSearchRowId? {
    val parts = id.split(':')
    if (parts.size >= 4 && parts[0] == "addon" && parts[1].toLongOrNull() != null) {
        return ParsedSearchRowId("addon:${parts[1]}", parts[2], parts.drop(3).joinToString(":").takeIf { it.isNotBlank() })
    }
    val start = if (parts.firstOrNull() == "local") 1 else 0
    if (parts.getOrNull(start) == "search" && parts.size >= start + 4 && parts.last().toIntOrNull() != null) {
        val connectionId = parts.subList(start + 1, parts.size - 2).joinToString(":").takeIf { it.isNotBlank() }
        return ParsedSearchRowId(connectionId, parts[parts.size - 2], localEngine = true)
    }
    val prefix = parts.firstOrNull()?.lowercase()
    if (prefix in setOf("iptv", "xtream", "m3u")) {
        if (parts.size >= 3 && parts[2].lowercase() in knownSearchKinds) {
            return ParsedSearchRowId("${parts[0]}:${parts[1]}", parts[2], parts.drop(3).joinToString(":").takeIf { it.isNotBlank() })
        }
        if (parts.size == 2 && parts[1].lowercase() in knownSearchKinds) {
            return ParsedSearchRowId(parts[0], parts[1])
        }
    }
    if (prefix == "live" && (parts.size == 1 || parts[1].lowercase() in setOf("tv", "channel", "channels", "iptv", "xtream", "m3u"))) {
        val connectionId = if (parts.size >= 3 && parts[1].lowercase() in setOf("iptv", "xtream", "m3u")) "${parts[1]}:${parts[2]}" else null
        return ParsedSearchRowId(connectionId, "live")
    }
    return null
}

private fun titleCaseWord(text: String): String = text.split(Regex("[^A-Za-z0-9]+")).filter(String::isNotBlank)
    .joinToString(" ") { word -> word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() } }

private fun searchTypeLabel(kind: String): String = when (kind.lowercase()) {
    "movie", "movies" -> "Movie"
    "series", "show", "shows", "tvshow", "tvshows" -> "Series"
    "anime" -> "Anime"
    "channel", "channels", "tv", "live" -> "Live TV"
    "vod" -> "VOD"
    else -> titleCaseWord(kind)
}

private fun isPureTypeLabel(text: String): Boolean = text.trim().lowercase() in setOf(
    "movie", "movies", "film", "films", "series", "show", "shows", "tv show", "tv shows", "tv series",
    "anime", "channel", "channels", "tv", "live", "live tv", "live channels", "vod", "iptv vod",
)

private fun redundantTypeLabels(kind: String): Set<String> = when (kind.lowercase()) {
    "movie", "movies" -> setOf("movie", "movies", "film", "films")
    "series", "show", "shows", "tvshow", "tvshows" -> setOf("series", "show", "shows", "tv show", "tv shows", "tv series")
    "anime" -> setOf("anime")
    "channel", "channels", "tv", "live" -> setOf("channel", "channels", "tv", "live", "live tv", "live channels")
    "vod" -> setOf("vod", "iptv vod")
    else -> setOf(kind.lowercase(), searchTypeLabel(kind).lowercase())
}

private fun trailingTypeSuffixes(kind: String): List<String> = when (kind.lowercase()) {
    "movie", "movies" -> listOf(" movies", " movie")
    "series", "show", "shows", "tvshow", "tvshows" -> listOf(" tv shows", " series", " shows")
    "anime" -> listOf(" anime")
    "channel", "channels", "tv", "live" -> listOf(" live tv", " channels", " channel", " tv")
    "vod" -> listOf(" vod")
    else -> listOf(" ${searchTypeLabel(kind).lowercase()}")
}

private fun stripAddonPrefix(text: String, addonName: String?): String {
    val addon = addonName?.trim()?.takeIf { it.isNotBlank() } ?: return text
    if (text.equals(addon, ignoreCase = true)) return ""
    for (separator in listOf(": ", " - ", " · ", " ")) {
        val prefix = addon + separator
        if (text.startsWith(prefix, ignoreCase = true)) {
            val rest = text.substring(prefix.length).trim()
            if (rest.isNotBlank()) return rest
        }
    }
    return text
}

private fun cleanCatalogName(raw: String, kind: String, addonName: String?): String? {
    var text = stripAddonPrefix(raw.trim(), addonName)
    if (text.isBlank()) return null
    val redundant = redundantTypeLabels(kind)
    if (text.lowercase() in redundant) return null
    for (suffix in trailingTypeSuffixes(kind)) {
        if (text.length > suffix.length && text.endsWith(suffix, ignoreCase = true)) {
            val trimmed = text.substring(0, text.length - suffix.length).trim()
            if (trimmed.isNotBlank()) {
                text = trimmed
                break
            }
        }
    }
    text = stripAddonPrefix(text, addonName)
    if (text.isBlank() || text.lowercase() in redundant) return null
    if (addonName != null && text.equals(addonName, ignoreCase = true)) return null
    return text
}

private fun lookupAddonName(row: SearchResultRow, parsed: ParsedSearchRowId?, addons: List<IntegrationConnection>): String? {
    if (addons.isEmpty()) return null
    val candidates = buildList {
        row.addon_id?.let { add("addon:$it") }
        parsed?.connectionId?.let { add(it) }
        add(row.provider_id)
        add(row.id)
        val cardProviders = row.cards.map { it.provider_id }.distinct()
        if (cardProviders.size == 1) add(cardProviders.single())
    }
    return candidates.firstNotNullOfOrNull { id -> addons.find { it.id == id }?.name?.trim()?.takeIf { it.isNotBlank() } }
}

private fun inferredCardKind(cards: List<Card>): String? {
    if (cards.isEmpty()) return null
    val categories = cards.map { it.searchCategory() }.distinct()
    return categories.singleOrNull()
}

private fun providerFallbackAddon(row: SearchResultRow, parsed: ParsedSearchRowId?): String? {
    val source = (parsed?.connectionId ?: row.provider_id).lowercase()
    return when {
        source == "iptv" || source.startsWith("iptv:") || source == "xtream" || source.startsWith("xtream:") ||
            source == "m3u" || source.startsWith("m3u:") -> "IPTV"
        else -> null
    }
}

internal fun searchRowLabel(row: SearchResultRow, addons: List<IntegrationConnection> = emptyList()): String {
    val parsed = parseSearchRowId(row.id)
    val installedAddon = lookupAddonName(row, parsed, addons)
    val segments = row.title.split(" · ").map { it.trim() }.filter { it.isNotBlank() }
    val localTitleSplit = parsed?.localEngine == true && segments.size >= 2
    val providerFirstSplit = !localTitleSplit && parsed != null && segments.size == 2 && isPureTypeLabel(segments[1])
    val titleAddon = when {
        localTitleSplit || providerFirstSplit -> segments[0]
        parsed != null && segments.size >= 2 && !isPureTypeLabel(segments[1]) &&
            (segments.size >= 3 || parsed.catalogId == null || !segments[1].equals(parsed.catalogId, ignoreCase = true)) -> segments[1]
        else -> null
    }
    val addonName = installedAddon ?: titleAddon ?: if (parsed != null) providerFallbackAddon(row, parsed) else null
    val kind = parsed?.kind ?: if (installedAddon != null) inferredCardKind(row.cards) else null
    if (kind == null) {
        return row.title.ifBlank { addonName ?: "Search results" }
    }
    val typeLabel = searchTypeLabel(kind)
    val rawCatalog = when {
        localTitleSplit || providerFirstSplit -> ""
        segments.isNotEmpty() -> segments[0]
        else -> ""
    }
    val disambiguator = when {
        parsed != null && segments.size >= 3 -> segments[2]
        parsed?.catalogId != null && segments.size == 2 && titleAddon == null && segments[1].equals(parsed.catalogId, ignoreCase = true) -> segments[1]
        else -> null
    }?.takeIf { it.isNotBlank() && !it.equals(addonName, ignoreCase = true) }
    val baseCatalog = cleanCatalogName(rawCatalog, kind, addonName)
    val catalog = when {
        baseCatalog != null && disambiguator != null && !baseCatalog.equals(disambiguator, ignoreCase = true) -> "$baseCatalog · $disambiguator"
        baseCatalog != null -> baseCatalog
        else -> null
    }
    return when {
        addonName != null && catalog != null -> "$typeLabel - $addonName: $catalog"
        addonName != null -> "$typeLabel - $addonName"
        catalog != null -> "$typeLabel: $catalog"
        else -> typeLabel
    }
}

internal const val SEARCHING = "Searching…"

private const val providerFailed = "This search provider could not respond. Try again."
private const val noMatchingTitles = "No matching titles"
private const val noChannelsMatch = "No channels match your search."
private const val needsCredentials = "This add-on needs valid credentials to search."

private fun SearchResultRow.errored(): Boolean = state == "Failed" && when (error_code) {
    "search_failed" -> true
    "credentials_required" -> false
    else -> message != needsCredentials
}

internal fun SearchResultRow.offersRetry(): Boolean = errored() || (state == "Ready" && message != null)

internal fun SearchResultRow.answered(): Boolean = state != "Loading" && state != "Pending"

internal fun searchFiltersFor(type: String?): Set<String> = when (type) {
    "series" -> setOf("Series", "Anime")
    "movie" -> setOf("Movies")
    else -> emptySet()
}

internal fun Card.searchCategory(): String = category ?: when (identity.kind) {
    "movie" -> "movie"
    "channel", "tv", "live" -> "channel"
    else -> "series"
}
internal fun searchGroups(cards: List<Card>, addons: List<IntegrationConnection>): List<SearchGroup> {
    return cards.groupBy { it.provider_id }.map { (providerId, titles) ->
        val provider = addons.find { it.id == providerId }?.name
        SearchGroup(providerId, provider ?: "Search results", titles.distinctBy(::searchCardKey))
    }
}

internal fun searchResultGroups(rows: List<SearchResultRow>, filters: Set<String> = emptySet(),
    addons: List<IntegrationConnection> = emptyList()): List<SearchGroup> = rows.map { row ->
    val cards = row.cards.filter { it.matchesSearchFilter(filters) }.distinctBy(::searchCardKey)
    val failed = row.offersRetry()
    val message = when {
        row.errored() -> providerFailed
        !row.answered() -> SEARCHING
        failed -> "Some search results are unavailable. Try again."
        else -> null
    }
    SearchGroup(row.id, searchRowLabel(row, addons), cards, message, failed)
}.filter { it.cards.isNotEmpty() || it.message != null }.let { groups ->
    val (returned, silent) = groups.partition { it.cards.isNotEmpty() }
    if (returned.isEmpty()) emptyList() else returned + silent
}

internal fun searchFailed(rows: List<SearchResultRow>): Boolean =
    rows.any { it.errored() } && rows.none { it.cards.isNotEmpty() }

internal fun searchNoResultsCopy(rows: List<SearchResultRow>, filters: Set<String> = emptySet()): String =
    when {
        searchFailed(rows) -> providerFailed
        filters.isNotEmpty() && filters.all { it == "Channels" } -> noChannelsMatch
        else -> noMatchingTitles
    }

internal fun Card.matchesSearchFilter(filters: Set<String>): Boolean = filters.isEmpty() || filters.any { filter ->
    when (filter) {
        "Movies" -> searchCategory() == "movie"
        "Series" -> searchCategory() == "series"
        "Anime" -> searchCategory() == "anime"
        "Channels" -> identity.kind in listOf("channel", "tv", "live") || searchCategory() == "channel"
        else -> true
    }
}

internal fun searchCardKey(card: Card): String = org.viptv.app.connection.cardLookupKey(card)

internal fun searchFocusKey(group: SearchGroup, card: Card): String = "${group.id.length}:${group.id}|${searchCardKey(card)}"
