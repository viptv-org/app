package org.viptv.app.connection

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.QueryControl

internal fun DiscoveryCatalog.selectionKey(): String =
    Json.encodeToString(listOf(connection_id ?: addon_id?.toString().orEmpty(), type, id))

internal fun DiscoveryControls.availableTypes(): List<String> {
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<String>()
    fun add(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isNotEmpty() && seen.add(trimmed.lowercase())) result += trimmed
    }
    media_types.forEach(::add)
    catalogs.forEach { add(it.type) }
    if (result.isEmpty()) {
        controls.find { it.id == "type" }?.choices.orEmpty().forEach { add(it.value) }
    }
    return result
}

internal fun DiscoveryControls.hasMediaType(type: String): Boolean =
    availableTypes().any { it.equals(type, ignoreCase = true) }

internal fun DiscoveryControls.typeControl(fallbackType: String? = null): QueryControl? {
    val existing = controls.find { it.id == "type" }
    val seen = LinkedHashSet<String>()
    val types = mutableListOf<String>()
    fun add(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isNotEmpty() && seen.add(trimmed.lowercase())) types += trimmed
    }
    availableTypes().forEach(::add)
    fallbackType?.let(::add)
    if (types.isEmpty()) return null
    val labels = existing?.choices.orEmpty()
        .filter { it.value.isNotBlank() && it.label.isNotBlank() }
        .associate { it.value.trim().lowercase() to it.label }
    val choices = types.map { value -> Choice(value, labels[value.lowercase()] ?: mediaTypeLabel(value)) }
    return QueryControl(
        id = "type",
        label = existing?.label?.takeIf(String::isNotBlank) ?: "Type",
        kind = ControlKind.SINGLECHOICE,
        required = false,
        choices = choices,
    )
}

internal fun mediaTypeLabel(kind: String): String = typeCopy(kind.trim()).first

internal fun DiscoveryControls.selectedCatalog(query: BrowseQuery): DiscoveryCatalog? {
    val matches = catalogs.filter {
        it.id == query.catalog && it.type.equals(query.type, ignoreCase = true) &&
            (query.connection_id == null || it.connection_id == query.connection_id) &&
            (query.addon_id == null || it.addon_id == query.addon_id)
    }
    return matches.find { it.connection_id == query.connection_id }
        ?: matches.distinctBy { it.connection_id to it.addon_id }.singleOrNull()
}

internal fun BrowseQuery.from(source: DiscoveryCatalog): BrowseQuery =
    copy(catalog = source.id, connection_id = source.connection_id, addon_id = source.addon_id)

internal fun DiscoveryControls.catalogSelection(key: String, type: String? = null): DiscoveryCatalog? =
    catalogs.find { it.selectionKey() == key }
        ?: catalogs.filter { it.id == key && (type == null || it.type.equals(type, ignoreCase = true)) }.singleOrNull()

internal fun DiscoveryControls.missingRequired(query: BrowseQuery): List<String> =
    (selectedCatalog(query)?.controls ?: controls.takeIf { catalogs.isEmpty() }.orEmpty())
        .filter { it.required && it.id != "type" && it.id != "catalog" && query.selections(it.id).none(String::isNotBlank) }
        .map { it.label }

internal fun BrowseQuery.withDefaultCatalog(controls: DiscoveryControls): BrowseQuery {
    if (catalog != null) return controls.selectedCatalog(this)?.let(::from) ?: this
    val candidates = controls.catalogs.filter { it.type.equals(type, ignoreCase = true) }
    val first = candidates.firstOrNull { candidate -> candidate.controls.none { it.required } }
        ?: candidates.firstOrNull { candidate -> candidate.controls.none { it.required && it.defaultRequiredValue() == null } }
        ?: candidates.firstOrNull() ?: return this
    return from(first).withRequiredDefaults(first)
}

// Mirrors the host's Home add-on row titles (server/src/engine_v3/home_titles.rs): say the type, name the add-on only on a clash.
internal fun DiscoveryCatalog.catalogTitle(peers: List<DiscoveryCatalog>): String {
    title?.let { return it }
    val typed = typedTitle()
    val shared = peers.count { it.typedTitle().lowercase() == typed.lowercase() } > 1
    return if (shared) "$typed · ${addonName()}" else typed
}

internal fun DiscoveryCatalog.catalogSource(peers: List<DiscoveryCatalog>): String {
    val title = catalogTitle(peers)
    val addon = connection_name.orEmpty().filterNot(Char::isISOControl).take(128).trim()
    return if (title != typedTitle() || addon.isEmpty()) title else "$title from $addon"
}

private fun DiscoveryCatalog.typedTitle(): String {
    val (label, typeWords) = typeCopy(type)
    val nameWords = wordsOf(name)
    val saysType = nameWords.any { it in typeWords } || wordsOf(label).all { it in nameWords }
    return if (saysType) name else "$name $label"
}

private fun typeCopy(kind: String): Pair<String, List<String>> = when (kind.lowercase()) {
    "movie" -> "Movies" to listOf("movie", "movies", "film", "films")
    "series" -> "Series" to listOf("series", "show", "shows")
    "anime" -> "Anime" to listOf("anime")
    "channel" -> "Channels" to listOf("channel", "channels")
    "tv" -> "TV" to listOf("tv")
    else -> titleCase(kind) to emptyList()
}

private fun DiscoveryCatalog.addonName(): String = connection_name.orEmpty()
    .filterNot(Char::isISOControl).take(128).trim().ifEmpty { "Stremio addon" }

private fun words(text: String): List<String> = buildList {
    var start = -1
    for (index in text.indices) {
        if (text[index].isLetterOrDigit()) {
            if (start < 0) start = index
        } else if (start >= 0) {
            add(text.substring(start, index))
            start = -1
        }
    }
    if (start >= 0) add(text.substring(start))
}

private fun wordsOf(text: String): List<String> = words(text).map { it.lowercase() }

private fun titleCase(kind: String): String = words(kind)
    .joinToString(" ") { it.take(1).uppercase() + it.drop(1) }
