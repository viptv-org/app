package org.viptv.app.features.settings

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.viptv.app.connection.SourceCredentialField
import org.viptv.app.connection.SourceIntegrationSchema

internal const val KEEP_SAVED_HINT = "Saved. Leave blank to keep it."

internal fun SourceIntegrationSchema.keepsSaved(field: SourceCredentialField) = connection_id != null && field.secret

internal fun SourceIntegrationSchema.recommendedProviders(): Set<String> {
    val offered = provider_choices.mapTo(HashSet()) { it.id }
    return RECOMMENDED_PROVIDER_IDS.filterTo(LinkedHashSet()) { it in offered }
        .take(maximum_providers.coerceAtLeast(0)).toSet()
}

internal fun SourceIntegrationSchema.initialProviders(): Set<String> {
    val offered = provider_choices.mapTo(HashSet()) { it.id }
    val saved = saved_providers.filter { it in offered }.distinct()
    return if (saved.isNotEmpty() && saved.size <= maximum_providers) saved.toSet() else recommendedProviders()
}

internal fun SourceIntegrationSchema.resolvedProviders(selected: Set<String>): Set<String> {
    val offered = provider_choices.mapTo(HashSet()) { it.id }
    val picked = selected.filterTo(LinkedHashSet()) { it in offered }
    return if (picked.isNotEmpty()) picked else recommendedProviders()
}

internal fun SourceIntegrationSchema.canSave(values: Map<String, String>) =
    credential_fields.all { !it.required || keepsSaved(it) || !values[it.id].isNullOrBlank() }

internal fun SourceIntegrationSchema.supportsAdultFilter(): Boolean =
    plugin_id.contains("m3u", true) || plugin_id.contains("playlist", true)

internal fun SourceIntegrationSchema.configuration(values: Map<String, String>, providers: Set<String>,
    hideAdult: Boolean = true): JsonObject = buildJsonObject {
    credential_fields.forEach { field -> values[field.id]?.trim()?.takeIf(String::isNotEmpty)?.let { put(field.id, it) } }
    if (provider_choices.isNotEmpty()) {
        val resolved = resolvedProviders(providers)
        put("providers", JsonArray(provider_choices.filter { it.id in resolved }.map { JsonPrimitive(it.id) }))
    }
    if (supportsAdultFilter()) put("filter_adult", hideAdult)
}

internal fun SourceIntegrationSchema.savedSummary(): String? {
    if (connection_id == null) return null
    val key = (credential_fields.firstOrNull { it.required }?.label ?: "Settings").replace(" API", "")
    return key + " saved" + (saved_provider_count?.let { " · $it provider${if (it == 1) "" else "s"}" } ?: "")
}
