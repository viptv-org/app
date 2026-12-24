package org.viptv.app.connection

import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.QueryControl
import org.viptv.engine.wire.QueryValue

internal fun QueryControl.defaultRequiredValue(): String? {
    if (!required || maximum_selections == 0L) return null
    return when (kind) {
        ControlKind.SINGLECHOICE, ControlKind.MULTICHOICE ->
            choices.firstOrNull { it.value.isNotBlank() && !it.label.equals("Any", ignoreCase = true) }?.value
                ?: choices.firstOrNull { it.value.isNotBlank() }?.value
        ControlKind.TOGGLE -> "true"
        ControlKind.TEXT, ControlKind.NUMBER, ControlKind.DATE -> null
    }
}

private fun QueryControl.validRequiredSelections(current: List<String>): List<String> {
    if (maximum_selections == 0L) return emptyList()
    val cleaned = current.filter(String::isNotBlank).distinct()
    return when (kind) {
        ControlKind.SINGLECHOICE -> {
            val allowed = choices.mapTo(HashSet()) { it.value }
            cleaned.filter { it in allowed }.take(1)
        }
        ControlKind.MULTICHOICE -> {
            val allowed = choices.mapTo(HashSet()) { it.value }
            val limit = maximum_selections?.toInt()?.coerceAtLeast(0)
            cleaned.filter { it in allowed }.let { if (limit != null) it.take(limit) else it }
        }
        ControlKind.TOGGLE -> cleaned.filter { it == "true" || it == "false" }.takeLast(1)
        ControlKind.TEXT, ControlKind.NUMBER, ControlKind.DATE -> cleaned.take(1)
    }
}

private fun BrowseQuery.withControlValues(control: QueryControl, selected: List<String>): BrowseQuery {
    val active = selected.distinct()
    if (active.isEmpty()) {
        return copy(
            genre = genre.takeUnless { control.id == "genre" },
            search = search.takeUnless { control.id == "search" },
            extras = extras - control.id,
            values = values.filterNot { it.id == control.id },
        )
    }
    if (control.kind == ControlKind.MULTICHOICE && (connection_id != null || active.size > 1)) {
        return copy(
            genre = genre.takeUnless { control.id == "genre" },
            search = search.takeUnless { control.id == "search" },
            extras = extras - control.id,
            values = values.filterNot { it.id == control.id } + QueryValue(control.id, active),
        )
    }
    val single = active.first()
    return when (control.id) {
        "genre" -> copy(genre = single, values = values.filterNot { it.id == "genre" })
        "search" -> copy(search = single, values = values.filterNot { it.id == "search" })
        else -> copy(extras = extras + (control.id to single), values = values.filterNot { it.id == control.id })
    }
}

internal fun BrowseQuery.withRequiredDefaults(catalog: DiscoveryCatalog?): BrowseQuery =
    withRequiredDefaults(catalog?.controls.orEmpty())

internal fun BrowseQuery.withRequiredDefaults(controls: DiscoveryControls): BrowseQuery {
    val active = controls.selectedCatalog(this)?.controls
        ?: controls.controls.takeIf { controls.catalogs.isEmpty() }.orEmpty()
    return withRequiredDefaults(active)
}

internal fun BrowseQuery.withRequiredDefaults(controls: List<QueryControl>): BrowseQuery {
    var updated = this
    for (control in controls) {
        if (!control.required || control.id == "type" || control.id == "catalog") continue
        val current = updated.selections(control.id)
        val valid = control.validRequiredSelections(current)
        val target = valid.ifEmpty { listOfNotNull(control.defaultRequiredValue()) }
        if (target != current) updated = updated.withControlValues(control, target)
    }
    return updated
}

internal fun BrowseQuery.forCatalog(next: DiscoveryCatalog?): BrowseQuery {
    val nextType = next?.type ?: type
    if (type.equals(nextType, ignoreCase = true) && catalog == next?.id && connection_id == next?.connection_id && addon_id == next?.addon_id)
        return withRequiredDefaults(next)
    var switched = next?.let(BrowseQuery(nextType)::from) ?: BrowseQuery(nextType)
    for (control in next?.controls.orEmpty()) {
        if (!control.required || control.id == "type" || control.id == "catalog") continue
        val preserved = when (control.kind) {
            ControlKind.SINGLECHOICE, ControlKind.MULTICHOICE, ControlKind.TOGGLE ->
                control.validRequiredSelections(selections(control.id))
            ControlKind.TEXT, ControlKind.NUMBER, ControlKind.DATE -> emptyList()
        }
        val target = preserved.ifEmpty { listOfNotNull(control.defaultRequiredValue()) }
        if (target.isNotEmpty()) switched = switched.withControlValues(control, target)
    }
    return switched
}

internal fun BrowseQuery.firstPage(): BrowseQuery = copy(skip = 0, cursor = null)

internal fun BrowseQuery.withSelections(id: String, selected: List<String>): BrowseQuery {
    val active = selected.distinct()
    return firstPage().copy(genre = genre.takeUnless { id == "genre" },
        search = search.takeUnless { id == "search" }, extras = extras - id,
        values = values.filterNot { it.id == id } +
            if (active.isEmpty()) emptyList() else listOf(QueryValue(id, active)))
}

internal fun BrowseQuery.selections(id: String): List<String> = values.find { it.id == id }?.values
    ?: (when (id) { "genre" -> genre; "search" -> search; else -> extras[id] })?.let(::listOf).orEmpty()
