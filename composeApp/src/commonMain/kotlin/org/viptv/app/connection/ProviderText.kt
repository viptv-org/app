package org.viptv.app.connection

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import org.viptv.app.format.decodeHtmlEntities
import org.viptv.app.format.providerPlainText

internal const val PROVIDER_PROSE_KEY = "description"

internal val ProviderTextKeys = setOf(
    "title", "subtitle", "cast", "genres", "alternate_titles", "certification", "badges",
    "display_name", "group_name", "label", "detail", "name", "addon_name", "provider_name", "quality", "size_label", "episode_title",
)

// Decoding is one-way for escaped markup (`&amp;amp;` becomes `&amp;`), so apply it once, where a response arrives.
internal fun JsonElement.decodeProviderText(): JsonElement = decodedUnder(null)

internal inline fun <reified T> Json.decodeProviderModel(raw: String): T = decodeFromJsonElement(parseToJsonElement(raw).decodeProviderText())

private fun JsonElement.decodedUnder(key: String?): JsonElement = when (this) {
    is JsonObject -> {
        var rewritten: MutableMap<String, JsonElement>? = null
        for ((name, value) in this) {
            val decoded = value.decodedUnder(name)
            if (decoded !== value) {
                if (rewritten == null) rewritten = LinkedHashMap(this)
                rewritten[name] = decoded
            }
        }
        if (rewritten == null) this else JsonObject(rewritten)
    }
    is JsonArray -> {
        var rewritten: MutableList<JsonElement>? = null
        for (index in indices) {
            val decoded = this[index].decodedUnder(key)
            if (decoded !== this[index]) {
                if (rewritten == null) rewritten = toMutableList()
                rewritten[index] = decoded
            }
        }
        if (rewritten == null) this else JsonArray(rewritten)
    }
    is JsonPrimitive -> if (isString && key != null) providerText(key, content)?.let(::JsonPrimitive) ?: this else this
}

private fun providerText(key: String, raw: String): String? {
    val decoded = when {
        key == PROVIDER_PROSE_KEY -> providerPlainText(raw)
        key in ProviderTextKeys && '&' in raw -> decodeHtmlEntities(raw)
        else -> return null
    }
    return decoded.takeIf { it != raw }
}
