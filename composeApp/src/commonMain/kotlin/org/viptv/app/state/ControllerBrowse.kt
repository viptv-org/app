package org.viptv.app.state

import org.viptv.app.components.ServerMessages
import org.viptv.app.connection.*
import kotlinx.coroutines.CancellationException

fun ApplicationController.browseFilter(id: String, value: String) {
    val prior = mutable.value.browseQuery
    if (id == "type" && value.isBlank()) return
    val catalog = if (id == "catalog") mutable.value.browseControls?.catalogSelection(value, prior.type) else null
    if (id == "catalog" && value.isNotBlank() && catalog == null) {
        updateState { next -> next.copy(error = "This catalog is no longer available. Choose another.") }
        return
    }
    val query = when (id) {
        "type" -> BrowseQuery(value)
        "catalog" -> prior.forCatalog(catalog)
        "genre" -> prior.firstPage().copy(genre = value.takeIf(String::isNotBlank), values = prior.values.filterNot { it.id == id })
        "search" -> prior.firstPage().copy(search = value.takeIf(String::isNotBlank), values = prior.values.filterNot { it.id == id })
        else -> prior.firstPage().copy(extras = if (value.isBlank()) prior.extras - id else prior.extras + (id to value),
            values = prior.values.filterNot { it.id == id })
    }
    applyBrowse(query)
}

fun ApplicationController.browseSelections(id: String, values: List<String>) {
    val prior = mutable.value.browseQuery
    applyBrowse(if (prior.selections(id) == values) prior else prior.withSelections(id, values))
}

fun ApplicationController.applyBrowse(query: BrowseQuery) {
    val state = mutable.value
    if (query != state.browseQuery || state.browseFailed()) readBrowse(query)
}

fun ApplicationController.retryBrowse() {
    val state = mutable.value
    if (state.busy) return
    updateState { it.copy(browseControls = it.browseControls?.takeIf { controls -> controls.lists(it.browseQuery) }) }
    readBrowse(askedBrowse())
}

internal fun ApplicationController.askedBrowse(): BrowseQuery =
    mutable.value.let { state -> browseAsked?.takeIf { it.first == state.screen }?.second ?: state.browseQuery }

internal fun ApplicationState.browseFailed(): Boolean = error != null && browseCards.isEmpty()

private fun DiscoveryControls.lists(query: BrowseQuery) = discovery.availability == "Available" && missingRequired(query).isEmpty()

private fun ApplicationController.readBrowse(query: BrowseQuery) =
    run(pending = { it.awaitingBrowse() }) { loadBrowse(query.firstPage()) }

fun ApplicationController.browseMore() {
    if (mutable.value.busy) return
    run {
        val next = mutable.value.browseNext ?: return@run
        val query = mutable.value.browseQuery
        val skip = next.toIntOrNull()
        loadBrowse(if (skip != null) query.copy(skip = skip, cursor = null) else query.copy(skip = 0, cursor = next), append = true)
    }
}

internal suspend fun ApplicationController.loadBrowse(query: BrowseQuery, append: Boolean = false, inPlace: Boolean = false) {
    if (!append) { browseAsked = mutable.value.screen to query; rememberNavigation(query) }
    val rules = mutable.value.listingRules
    val profile = requireNotNull(mutable.value.selectedProfile)
    val controls = mutable.value.let { state -> state.browseControls.takeIf { !state.outdated(state.screen) && state.sharesControls(query) } }
    // Fast 1-RTT API v4 Browse path: fetches controls (if ETag missed) + first page in ONE request!
    val remote = connection
    if (local == null && remote != null && remote.v4Supported && !append && controls == null && query.search == null) {
        val unified = remote.browseV4(profile, query)
        val scoped = unified.controls
        if (scoped != null) {
            val types = scoped.availableTypes()
            cancelDiscoveryMediaTypesRefresh()
            if (scoped.discovery.availability != "Available") {
                updateState { next -> next.copy(browseQuery = query, browseControls = scoped, discoveryMediaTypes = types,
                    browseCards = emptyList(), browseNext = null, browseFailures = emptyList(),
                    error = ServerMessages.human(scoped.discovery.message, "Configure a browsing integration for this profile.")) }
                return
            }
            val selected = query.resolved(scoped)
            if (selected != query) rememberNavigation(selected)
            updateState { next -> next.copy(browseQuery = selected, browseControls = scoped, discoveryMediaTypes = types,
                browseCards = unified.page.cards.distinctBy(::cardLookupKey), browseNext = unified.page.next_cursor,
                browseFor = next.screen, browseFailures = unified.page.failures, browsePageError = null).listed(next.screen, rules) }
            return
        }
    }
    val initialControls = controls ?: (local?.discoveryControls(profile, query.type) ?: requireNotNull(connection).discoveryControls(query.type, query.genre))
    val available = initialControls.availableTypes()
    val resolvedQuery = if (!append && mutable.value.screen == Screen.Discover && available.isNotEmpty() &&
        available.none { it.equals(query.type, ignoreCase = true) }) {
        BrowseQuery(available.first())
    } else query
    val scoped = if (!resolvedQuery.type.equals(query.type, ignoreCase = true) &&
        initialControls.catalogs.none { it.type.equals(resolvedQuery.type, ignoreCase = true) }) {
        local?.discoveryControls(profile, resolvedQuery.type)
            ?: requireNotNull(connection).discoveryControls(resolvedQuery.type, resolvedQuery.genre)
    } else initialControls
    val types = scoped.availableTypes()
    cancelDiscoveryMediaTypesRefresh()
    if (scoped.discovery.availability != "Available") {
        updateState { next -> next.copy(browseQuery = resolvedQuery, browseControls = scoped, discoveryMediaTypes = types,
            browseCards = emptyList(), browseNext = null, browseFailures = emptyList(),
            error = ServerMessages.human(scoped.discovery.message, "Configure a browsing integration for this profile.")) }
        return
    }
    val timeframe = scoped.controls.find { it.id == "timeframe" }
    val priorTimeframe = resolvedQuery.extras["timeframe"]
    val scopedQuery: BrowseQuery = if (priorTimeframe != null && timeframe != null && timeframe.choices.none { it.value == priorTimeframe })
        resolvedQuery.copy(extras = resolvedQuery.extras - "timeframe" + listOfNotNull(timeframe.choices.firstOrNull()?.let { "timeframe" to it.value }).toMap())
    else resolvedQuery
    val selected = scopedQuery.resolved(scoped)
    if (!append && selected != query) rememberNavigation(selected)
    updateState { next -> next.copy(browseQuery = selected, browseControls = scoped, discoveryMediaTypes = types,
        browseCards = if (append || inPlace) next.browseCards else emptyList(), browseNext = if (append || inPlace) next.browseNext else null,
        browseFailures = if (append || inPlace) next.browseFailures else emptyList(), browsePageError = null) }
    val required = scoped.missingRequired(selected)
    if (required.isNotEmpty()) {
        updateState { next -> (if (append) next else next.copy(browseCards = emptyList(), browseNext = null, browseFailures = emptyList())
            .listed(next.screen, rules)).copy(error = "Choose the required filters: ${required.joinToString()}.") }
        return
    }
    val read = try {
        local?.let { it.browse(profile, selected) }
            ?: requireNotNull(connection).browse(selected, scoped)
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        if (append && !(e is RemoteFailure && e.sessionExpired)) {
            updateState { it.copy(browsePageError = failureMessage(e) ?: "Could not load more.") }
            return
        }
        throw e
    }
    updateState { next -> next.copy(browseQuery = selected, browseControls = scoped, discoveryMediaTypes = types,
        browseCards = ((if (append) next.browseCards else emptyList()) + read.cards).distinctBy(::cardLookupKey),
        browseNext = read.next_cursor, browseFor = if (append) next.browseFor else next.screen,
        browseFailures = if (append) next.browseFailures else read.failures).let { if (append) it else it.listed(it.screen, rules) } }
}
