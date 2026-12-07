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
import org.viptv.app.connection.typeControl
import org.viptv.app.connection.withRequiredDefaults
import org.viptv.app.state.Screen
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.QueryControl

internal fun browseFacets(controls: DiscoveryControls?, query: BrowseQuery, showType: Boolean): List<QueryControl> {
    if (controls == null) return emptyList()
    val catalog = controls.selectedCatalog(query)
    val peers = controls.catalogs.any { it.type.equals(query.type, ignoreCase = true) }
    val rawFields = if (catalog == null) controls.controls
    else controls.controls.filter { it.id in listOf("type", "catalog") } + catalog.controls.filter { it.id !in listOf("type", "catalog") }
    val typeFacet = if (showType) controls.typeControl() else null
    val fields = buildList {
        if (typeFacet != null && rawFields.none { it.id == "type" }) add(typeFacet)
        rawFields.forEach { field ->
            if (field.id == "type") {
                if (typeFacet != null) add(typeFacet)
            } else {
                add(field)
            }
        }
    }
    return fields.filter { (showType || it.id != "type") && (it.id != "search" || catalog != null) &&
        it.maximum_selections != 0L && !(peers && it.id == "catalog") }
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
    val typeFacet = remember(facets) { facets.firstOrNull { it.id == "type" } }
    val filterFacets = remember(facets) { facets.filterNot { it.id == "type" } }
    val applied = remember(facets, query) { appliedFacets(facets, query) }
    val peers = remember(controls, query.type) { controls?.catalogs?.filter { it.type.equals(query.type, ignoreCase = true) }.orEmpty() }
    val catalog = controls?.selectedCatalog(query)
    FilterBar(modifier, gutter, clear = if (applied.isNotEmpty()) ({ applyQuery(clearedFilters(query, catalog)) }) else null, down = down) {
        if (typeFacet != null) {
            item(key = "facet:type") {
                QueryControlFilter(typeFacet, query.facetValues(typeFacet), { changed(typeFacet.id, it) }, { multipleChanged(typeFacet.id, it) },
                    impliedAny = false)
            }
        }
        if (peers.isNotEmpty()) {
            item(key = "catalog") { CatalogSelect(peers, catalog, catalogOpen) { applyQuery(query.forCatalog(it)) } }
        }
        if ((typeFacet != null || peers.isNotEmpty()) && filterFacets.isNotEmpty()) {
            item(key = "catalog:divider") { FilterDivider() }
        }
        filterFacets.forEach { control ->
            item(key = "facet:${control.id}") {
                QueryControlFilter(control, query.facetValues(control), { changed(control.id, it) }, { multipleChanged(control.id, it) },
                    impliedAny = true)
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
