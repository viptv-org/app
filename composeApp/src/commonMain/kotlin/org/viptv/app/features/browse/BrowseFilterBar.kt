package org.viptv.app.features.browse

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.components.FilterBar
import org.viptv.app.components.FilterDivider
import org.viptv.app.components.QueryControlFilter
import org.viptv.app.components.SearchableSelect
import org.viptv.app.components.SelectOption
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.catalogTitle
import org.viptv.app.connection.defaultRequiredValue
import org.viptv.app.connection.firstPage
import org.viptv.app.connection.forCatalog
import org.viptv.app.connection.selectedCatalog
import org.viptv.app.connection.selectionKey
import org.viptv.app.connection.selections
import org.viptv.app.connection.withRequiredDefaults
import org.viptv.app.state.Screen
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.QueryControl

private val CHOICE_CONTROL_KINDS = setOf(ControlKind.SINGLECHOICE, ControlKind.MULTICHOICE)

private fun discoverTypeLabel(kind: String): String = when (kind.lowercase()) {
    "movie" -> "Movies"
    "series" -> "Series"
    "anime" -> "Anime"
    "channel" -> "Channels"
    "tv" -> "TV"
    else -> kind.split('_', '-', ' ')
        .filter(String::isNotBlank)
        .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }
        .ifEmpty { kind }
}

private fun discoverTypeControl(controls: DiscoveryControls, query: BrowseQuery): QueryControl {
    val existing = controls.controls.firstOrNull { it.id == "type" }
    val choices = mutableListOf<Choice>()
    val seen = HashSet<String>()
    fun addChoice(value: String, label: String) {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || !seen.add(trimmed)) return
        choices += Choice(trimmed, label.ifBlank { discoverTypeLabel(trimmed) })
    }
    existing?.choices.orEmpty().forEach { addChoice(it.value, it.label) }
    controls.media_types.forEach { addChoice(it, discoverTypeLabel(it)) }
    controls.catalogs.forEach { addChoice(it.type, discoverTypeLabel(it.type)) }
    addChoice(query.type, discoverTypeLabel(query.type))
    if (choices.isEmpty()) {
        addChoice("movie", discoverTypeLabel("movie"))
        addChoice("series", discoverTypeLabel("series"))
    }
    return QueryControl(
        id = "type",
        label = existing?.label?.takeIf(String::isNotBlank) ?: "Type",
        kind = ControlKind.SINGLECHOICE,
        required = false,
        choices = choices,
    )
}

internal fun browseFacets(controls: DiscoveryControls?, query: BrowseQuery, showType: Boolean): List<QueryControl> {
    if (controls == null) return emptyList()
    val catalog = controls.selectedCatalog(query)
    val peers = controls.catalogs.any { it.type == query.type }
    if (showType) {
        val result = mutableListOf<QueryControl>()
        result += discoverTypeControl(controls, query)
        if (!peers) {
            controls.controls.firstOrNull {
                it.id == "catalog" && it.kind in CHOICE_CONTROL_KINDS && it.maximum_selections != 0L
            }?.let(result::add)
        }
        val genreSource = catalog?.controls ?: controls.controls
        genreSource.firstOrNull {
            it.id == "genre" && it.kind in CHOICE_CONTROL_KINDS && it.maximum_selections != 0L
        }?.let(result::add)
        return result
    }
    val fields = if (catalog == null) controls.controls
    else controls.controls.filter { it.id == "catalog" } + catalog.controls.filter { it.id !in listOf("type", "catalog") }
    return fields.filter {
        it.id != "type" && it.id != "search" && it.kind != ControlKind.TEXT &&
            it.maximum_selections != 0L && !(peers && it.id == "catalog")
    }
}

internal fun BrowseQuery.facetValues(control: QueryControl): List<String> =
    if (control.id == "type") listOf(type) else selections(control.id).filter(String::isNotBlank)

internal fun appliedFacets(facets: List<QueryControl>, query: BrowseQuery): List<QueryControl> =
    facets.filter { control ->
        if (control.id == "type") return@filter false
        val current = query.facetValues(control)
        if (current.isEmpty()) return@filter false
        val default = control.defaultRequiredValue()
        default == null || current != listOf(default)
    }

internal fun clearedFilters(query: BrowseQuery, catalog: DiscoveryCatalog? = null): BrowseQuery =
    query.firstPage().copy(genre = null, search = null, extras = emptyMap(), values = emptyList())
        .withRequiredDefaults(catalog)

internal data class AppliedChip(val id: String, val value: String, val label: String, val multiple: Boolean)

internal fun appliedChips(facets: List<QueryControl>, query: BrowseQuery): List<AppliedChip> =
    appliedFacets(facets, query).flatMap { control ->
        query.facetValues(control).map { value ->
            AppliedChip(control.id, value, control.choices.find { it.value == value }?.label ?: value,
                control.kind != ControlKind.SINGLECHOICE)
        }
    }

internal fun browseNoun(screen: Screen): String = when (screen) {
    Screen.Movies -> "movies"
    Screen.Series -> "series"
    Screen.Anime -> "anime"
    else -> "titles"
}

@Composable
internal fun BrowseFilterBar(controls: DiscoveryControls?, query: BrowseQuery, showType: Boolean,
    changed: (String, String) -> Unit, multipleChanged: (String, List<String>) -> Unit, applyQuery: (BrowseQuery) -> Unit,
    catalogOpen: MutableState<Boolean>, modifier: Modifier = Modifier, gutter: Dp = 0.dp, down: FocusRequester? = null, extra: LazyListScope.() -> Unit = {}) {
    val facets = remember(controls, query, showType) { browseFacets(controls, query, showType) }
    val applied = remember(facets, query) { appliedFacets(facets, query) }
    val peers = remember(controls, query.type) { controls?.catalogs?.filter { it.type == query.type }.orEmpty() }
    val catalog = controls?.selectedCatalog(query)
    val typeFacet = facets.firstOrNull { it.id == "type" }
    val otherFacets = if (typeFacet != null) facets.filterNot { it.id == "type" } else facets
    FilterBar(modifier, gutter, clear = if (applied.isNotEmpty()) ({ applyQuery(clearedFilters(query, catalog)) }) else null, down = down) {
        if (typeFacet != null) {
            item(key = "facet:${typeFacet.id}") {
                QueryControlFilter(typeFacet, query.facetValues(typeFacet), { changed(typeFacet.id, it) }, { multipleChanged(typeFacet.id, it) },
                    impliedAny = false)
            }
        }
        if (peers.isNotEmpty()) {
            item(key = "catalog") { CatalogSelect(peers, catalog, catalogOpen) { applyQuery(query.forCatalog(it)) } }
            if (otherFacets.isNotEmpty()) item(key = "catalog:divider") { FilterDivider() }
        }
        otherFacets.forEach { control ->
            item(key = "facet:${control.id}") {
                QueryControlFilter(control, query.facetValues(control), { changed(control.id, it) }, { multipleChanged(control.id, it) },
                    impliedAny = control.id != "type")
            }
        }
        extra()
    }
}

@Composable
private fun CatalogSelect(peers: List<DiscoveryCatalog>, catalog: DiscoveryCatalog?, open: MutableState<Boolean>, select: (DiscoveryCatalog) -> Unit) {
    val options = remember(peers) {
        peers.map { peer ->
            val name = peer.catalogTitle(peers)
            SelectOption(peer.selectionKey(), name, peer.connection_name?.takeIf { it.isNotBlank() && !name.contains(it) })
        }
    }
    SearchableSelect("Catalog", options, listOfNotNull(catalog?.selectionKey()),
        { key -> peers.firstOrNull { it.selectionKey() == key.firstOrNull() }?.let(select) },
        anyLabel = null, placeholder = "Choose", searchPlaceholder = "Search catalogs", open = open)
}
