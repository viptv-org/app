package org.viptv.app.features.search

import org.viptv.engine.wire.Card
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.app.connection.SearchResultRow

internal data class SearchGroup(val id: String, val label: String, val cards: List<Card>, val message: String? = null, val failed: Boolean = false)
internal val searchFilterOptions = listOf("All", "Movies", "Series", "Anime", "Channels")

private val catalogTitleQualifiers = setOf(
    "popular", "trending", "top", "new", "latest", "featured", "all", "fresh", "hot", "best", "discover",
)

private fun searchRowKind(id: String): String? {
    val parts = id.split(':')
    if (parts.size >= 4 && parts[0] == "addon" && parts[1].toLongOrNull() != null) return parts[2]
    val start = if (parts.firstOrNull() == "local") 1 else 0
    if (parts.getOrNull(start) == "search" && parts.size >= start + 4 && parts.last().toIntOrNull() != null)
        return parts[parts.size - 2]
    return null
}

private fun searchKindLabel(kind: String): String? = when (kind.lowercase()) {
    "movie", "movies" -> "Movies"
    "series" -> "Series"
    "anime" -> "Anime"
    "channel", "channels", "tv" -> "Channels"
    else -> null
}

private fun catalogTitleLabel(title: String): String? {
    val words = title.substringBefore(" · ").trim().split(Regex("\\s+")).filter(String::isNotBlank)
    if (words.size < 2) return null
    val label = searchKindLabel(words.last()) ?: return null
    val qualifier = words.dropLast(1).joinToString(" ").lowercase()
    return label.takeIf { qualifier in catalogTitleQualifiers }
}

internal fun searchRowLabel(row: SearchResultRow): String =
    searchRowKind(row.id)?.let(::searchKindLabel) ?: catalogTitleLabel(row.title) ?: row.title

private const val providerFailed = "This search provider could not respond. Try again."
private const val noMatchingTitles = "No matching titles"
private const val noChannelsMatch = "No channels match your search."
private const val needsCredentials = "This add-on needs valid credentials to search."

private fun SearchResultRow.errored(): Boolean = state == "Failed" && when (error_code) {
    "search_failed" -> true
    "credentials_required" -> false
    else -> message != needsCredentials
}

internal fun searchFiltersFor(type: String?): Set<String> = when (type) {
    "series" -> setOf("Series", "Anime")
    "movie" -> setOf("Movies")
    else -> emptySet()
}

internal fun Card.searchCategory(): String = category ?: when (identity.kind) {
    "movie" -> "movie"
    "channel", "tv" -> "channel"
    else -> "series"
}
internal fun searchGroups(cards: List<Card>, addons: List<IntegrationConnection>): List<SearchGroup> {
    return cards.groupBy { it.provider_id }.map { (providerId, titles) ->
        val provider = addons.find { it.id == providerId }?.name
        SearchGroup(providerId, provider ?: "Search results", titles.distinctBy(::searchCardKey))
    }
}

internal fun searchResultGroups(rows: List<SearchResultRow>, filters: Set<String> = emptySet()): List<SearchGroup> = rows.map { row ->
    val cards = row.cards.filter { it.matchesSearchFilter(filters) }.distinctBy(::searchCardKey)
    val failed = row.errored() || (row.state == "Ready" && row.message != null)
    val message = when {
        row.errored() -> providerFailed
        row.state == "Loading" || row.state == "Pending" -> "Searching…"
        failed -> "Some search results are unavailable. Try again."
        else -> null
    }
    SearchGroup(row.id, searchRowLabel(row), cards, message, failed)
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
        "Channels" -> identity.kind in listOf("channel", "tv")
        else -> true
    }
}

internal fun searchCardKey(card: Card): String = org.viptv.app.connection.cardLookupKey(card)

internal fun searchFocusKey(group: SearchGroup, card: Card): String = "${group.id.length}:${group.id}|${searchCardKey(card)}"
