package org.viptv.app.connection

import androidx.compose.runtime.Immutable
import io.ktor.http.*
import kotlinx.serialization.json.*

@Immutable
data class LiveViewSettings(
    val mode: String = "raw",
    val activeLineupId: String? = null,
    val combineSources: Boolean = true,
    val autoEpgHeal: Boolean = true,
)

@Immutable
data class LiveCategoryRuleItem(
    val sourceId: String,
    val sourceName: String,
    val categoryId: String,
    val name: String,
    val customName: String? = null,
    val channelCount: Long = 0L,
    val isAdult: Boolean = false,
    val hidden: Boolean = false,
    val sortOrder: Int? = null,
) {
    val displayName: String get() = customName?.takeIf { it.isNotBlank() } ?: name
    val key: String get() = "$sourceId:$categoryId"
}

@Immutable
data class LiveCategoryRuleUpdate(
    val sourceId: String,
    val categoryId: String,
    val hidden: Boolean,
    val customName: String? = null,
    val sortOrder: Int? = null,
)

@Immutable
data class LiveLineupPreset(
    val id: String,
    val name: String,
    val country: String = "",
    val description: String = "",
    val channelCount: Long = 0L,
    val categoryCount: Long = 0L,
)

@Immutable
data class LiveCustomCategory(
    val id: Long,
    val name: String,
    val sortOrder: Int = 0,
    val channelCount: Long = 0L,
)

@Immutable
data class LiveCustomCategoryChannel(
    val sourceId: String,
    val rawChannelId: String,
)

@Immutable
data class LiveLineupsCatalog(
    val presets: List<LiveLineupPreset> = emptyList(),
    val customCategories: List<LiveCustomCategory> = emptyList(),
    val gapReview: Boolean? = null,
)

@Immutable
data class LiveLineupCategoryMatch(
    val name: String,
    val matched: Long = 0L,
    val total: Long = 0L,
)

@Immutable
data class LiveLineupSampleStream(
    val sourceId: String,
    val streamName: String,
    val method: String = "",
    val score: Int = 0,
    val quality: String = "",
)

@Immutable
data class LiveLineupSample(
    val channelNumber: Long = 0L,
    val channelName: String,
    val categoryName: String = "",
    val streams: List<LiveLineupSampleStream> = emptyList(),
)

@Immutable
data class LiveLineupPreview(
    val lineupId: String,
    val matchedChannels: Long = 0L,
    val totalLineupChannels: Long = 0L,
    val matchedStreams: Long = 0L,
    val categories: List<LiveLineupCategoryMatch> = emptyList(),
    val samples: List<LiveLineupSample> = emptyList(),
)

@Immutable
data class LiveHealthStatus(
    val state: String = "idle",
    val checked: Long = 0L,
    val total: Long = 0L,
    val alive: Long = 0L,
    val dead: Long = 0L,
    val skipped: Long = 0L,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val scope: String? = null,
) {
    val running: Boolean get() = state == "running"
    val completed: Boolean get() = state == "completed"
    val cancelled: Boolean get() = state == "cancelled"
}

@Immutable
data class LiveEpgHealSample(
    val channelName: String,
    val epgId: String,
    val method: String = "",
)

@Immutable
data class LiveEpgHealResult(
    val scanned: Long = 0L,
    val missingBefore: Long = 0L,
    val healed: Long = 0L,
    val remainingMissing: Long = 0L,
    val samples: List<LiveEpgHealSample> = emptyList(),
    val applied: Boolean = false,
)

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull

private fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.booleanOrNull

private fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.longOrNull

private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.intOrNull

private fun liveOrganizeInvalid(): RemoteFailure =
    RemoteFailure(502, "The server returned invalid Live TV organizer data. Try again or update the server.")

private fun decodeLiveViewSettings(element: JsonElement, fallback: LiveViewSettings = LiveViewSettings()): LiveViewSettings {
    val obj = element as? JsonObject ?: throw liveOrganizeInvalid()
    return LiveViewSettings(
        mode = obj.str("mode") ?: fallback.mode,
        activeLineupId = if ("active_lineup_id" in obj) obj.str("active_lineup_id") else fallback.activeLineupId,
        combineSources = obj.bool("combine_sources") ?: fallback.combineSources,
        autoEpgHeal = obj.bool("auto_epg_heal") ?: fallback.autoEpgHeal,
    )
}

private fun decodeLiveCategoryRuleItem(element: JsonElement): LiveCategoryRuleItem {
    val obj = element as? JsonObject ?: throw liveOrganizeInvalid()
    return LiveCategoryRuleItem(
        sourceId = obj.str("source_id") ?: throw liveOrganizeInvalid(),
        sourceName = obj.str("source_name") ?: obj.str("source_id").orEmpty(),
        categoryId = obj.str("category_id") ?: throw liveOrganizeInvalid(),
        name = obj.str("name") ?: throw liveOrganizeInvalid(),
        customName = obj.str("custom_name"),
        channelCount = obj.long("channel_count") ?: 0L,
        isAdult = obj.bool("is_adult") ?: false,
        hidden = obj.bool("hidden") ?: false,
        sortOrder = obj.int("sort_order"),
    )
}

private fun decodeLiveLineupPreset(element: JsonElement): LiveLineupPreset {
    val obj = element as? JsonObject ?: throw liveOrganizeInvalid()
    return LiveLineupPreset(
        id = obj.str("id") ?: throw liveOrganizeInvalid(),
        name = obj.str("name") ?: throw liveOrganizeInvalid(),
        country = obj.str("country").orEmpty(),
        description = obj.str("description").orEmpty(),
        channelCount = obj.long("channel_count") ?: 0L,
        categoryCount = obj.long("category_count") ?: 0L,
    )
}

private fun decodeLiveCustomCategory(element: JsonElement): LiveCustomCategory {
    val obj = element as? JsonObject ?: throw liveOrganizeInvalid()
    return LiveCustomCategory(
        id = obj.long("id") ?: throw liveOrganizeInvalid(),
        name = obj.str("name") ?: throw liveOrganizeInvalid(),
        sortOrder = obj.int("sort_order") ?: 0,
        channelCount = obj.long("channel_count") ?: 0L,
    )
}

private fun decodeLiveLineupPreview(element: JsonElement, fallbackLineupId: String = ""): LiveLineupPreview {
    val obj = element as? JsonObject ?: throw liveOrganizeInvalid()
    val categories = (obj["categories"] as? JsonArray).orEmpty().mapNotNull { entry ->
        val row = entry as? JsonObject ?: return@mapNotNull null
        val name = row.str("name") ?: return@mapNotNull null
        LiveLineupCategoryMatch(
            name = name,
            matched = row.long("matched") ?: 0L,
            total = row.long("total") ?: 0L,
        )
    }
    val samples = (obj["samples"] as? JsonArray).orEmpty().mapNotNull { entry ->
        val row = entry as? JsonObject ?: return@mapNotNull null
        val channelName = row.str("channel_name") ?: return@mapNotNull null
        val streams = (row["streams"] as? JsonArray).orEmpty().mapNotNull { streamEntry ->
            val stream = streamEntry as? JsonObject ?: return@mapNotNull null
            val streamName = stream.str("stream_name") ?: return@mapNotNull null
            LiveLineupSampleStream(
                sourceId = stream.str("source_id").orEmpty(),
                streamName = streamName,
                method = stream.str("method").orEmpty(),
                score = stream.int("score") ?: 0,
                quality = stream.str("quality").orEmpty(),
            )
        }
        LiveLineupSample(
            channelNumber = row.long("channel_number") ?: 0L,
            channelName = channelName,
            categoryName = row.str("category_name").orEmpty(),
            streams = streams,
        )
    }
    return LiveLineupPreview(
        lineupId = obj.str("lineup_id") ?: fallbackLineupId,
        matchedChannels = obj.long("matched_channels") ?: 0L,
        totalLineupChannels = obj.long("total_lineup_channels") ?: 0L,
        matchedStreams = obj.long("matched_streams") ?: 0L,
        categories = categories,
        samples = samples,
    )
}

private fun decodeLiveHealthStatus(element: JsonElement): LiveHealthStatus {
    val obj = element as? JsonObject ?: throw liveOrganizeInvalid()
    return LiveHealthStatus(
        state = obj.str("state") ?: "idle",
        checked = obj.long("checked") ?: 0L,
        total = obj.long("total") ?: 0L,
        alive = obj.long("alive") ?: 0L,
        dead = obj.long("dead") ?: 0L,
        skipped = obj.long("skipped") ?: 0L,
        startedAt = obj.long("started_at"),
        finishedAt = obj.long("finished_at"),
        scope = obj.str("scope"),
    )
}

private fun decodeLiveEpgHealResult(element: JsonElement, applied: Boolean): LiveEpgHealResult {
    val obj = element as? JsonObject ?: throw liveOrganizeInvalid()
    val samples = (obj["samples"] as? JsonArray).orEmpty().mapNotNull { entry ->
        val row = entry as? JsonObject ?: return@mapNotNull null
        val channelName = row.str("channel_name") ?: return@mapNotNull null
        val epgId = row.str("new_epg_id") ?: row.str("epg_id") ?: return@mapNotNull null
        LiveEpgHealSample(
            channelName = channelName,
            epgId = epgId,
            method = row.str("method").orEmpty(),
        )
    }
    return LiveEpgHealResult(
        scanned = obj.long("scanned") ?: 0L,
        missingBefore = obj.long("missing_before") ?: 0L,
        healed = obj.long("healed") ?: 0L,
        remainingMissing = obj.long("remaining_missing") ?: 0L,
        samples = samples,
        applied = applied,
    )
}

suspend fun RemoteConnection.liveViewSettings(): LiveViewSettings =
    decodeLiveViewSettings(call("/api/iptv/live/settings"))

suspend fun RemoteConnection.updateLiveViewSettings(
    settings: LiveViewSettings,
    base: LiveViewSettings? = null,
): LiveViewSettings =
    decodeLiveViewSettings(
        call(
            "/api/iptv/live/settings",
            HttpMethod.Put,
            buildJsonObject {
                if (base?.mode != settings.mode) put("mode", settings.mode)
                if (base == null || base.activeLineupId != settings.activeLineupId) put("active_lineup_id", settings.activeLineupId)
                if (base?.combineSources != settings.combineSources) put("combine_sources", settings.combineSources)
                if (base?.autoEpgHeal != settings.autoEpgHeal) put("auto_epg_heal", settings.autoEpgHeal)
            },
        ),
        fallback = settings,
    )

suspend fun RemoteConnection.liveCategoryRules(): List<LiveCategoryRuleItem> {
    val obj = call("/api/iptv/live/categories") as? JsonObject ?: throw liveOrganizeInvalid()
    val items = obj["items"] as? JsonArray ?: throw liveOrganizeInvalid()
    return items.map(::decodeLiveCategoryRuleItem)
}

suspend fun RemoteConnection.updateLiveCategoryRules(rules: List<LiveCategoryRuleUpdate>): List<LiveCategoryRuleItem>? {
    val body = buildJsonObject {
        putJsonArray("rules") {
            rules.forEach { rule ->
                addJsonObject {
                    put("source_id", rule.sourceId)
                    put("category_id", rule.categoryId)
                    put("hidden", rule.hidden)
                    if (rule.customName != null) put("custom_name", rule.customName) else put("custom_name", JsonNull)
                    if (rule.sortOrder != null) put("sort_order", rule.sortOrder) else put("sort_order", JsonNull)
                }
            }
        }
    }
    val response = call("/api/iptv/live/categories", HttpMethod.Put, body) as? JsonObject ?: return null
    val items = response["items"] as? JsonArray ?: return null
    return items.map(::decodeLiveCategoryRuleItem)
}

suspend fun RemoteConnection.liveLineups(): LiveLineupsCatalog {
    val obj = call("/api/iptv/live/lineups") as? JsonObject ?: throw liveOrganizeInvalid()
    val presets = (obj["presets"] as? JsonArray).orEmpty().map(::decodeLiveLineupPreset)
    val customCategories = (obj["custom_categories"] as? JsonArray).orEmpty().map(::decodeLiveCustomCategory)
    val review = (obj["gap_review"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
    return LiveLineupsCatalog(presets, customCategories, gapReview = review)
}

private fun lineupRequestBody(
    lineupId: String,
    sensitivity: String,
    preserveExisting: Boolean,
    sourceIds: List<String>?,
): JsonObject = buildJsonObject {
    put("lineup_id", lineupId)
    put("sensitivity", sensitivity)
    put("preserve_existing", preserveExisting)
    if (sourceIds != null) putJsonArray("source_ids") { sourceIds.forEach(::add) }
}

suspend fun RemoteConnection.previewLiveLineup(
    lineupId: String,
    sensitivity: String = "balanced",
    preserveExisting: Boolean = false,
    sourceIds: List<String>? = null,
): LiveLineupPreview = decodeLiveLineupPreview(
    call("/api/iptv/live/lineups/preview", HttpMethod.Post, lineupRequestBody(lineupId, sensitivity, preserveExisting, sourceIds)),
    fallbackLineupId = lineupId,
)

suspend fun RemoteConnection.applyLiveLineup(
    lineupId: String,
    sensitivity: String = "balanced",
    preserveExisting: Boolean = false,
    sourceIds: List<String>? = null,
): LiveLineupPreview = decodeLiveLineupPreview(
    call("/api/iptv/live/lineups/apply", HttpMethod.Post, lineupRequestBody(lineupId, sensitivity, preserveExisting, sourceIds)),
    fallbackLineupId = lineupId,
)

suspend fun RemoteConnection.createLiveCustomCategory(name: String, sortOrder: Int = 0): LiveCustomCategory =
    decodeLiveCustomCategory(
        call(
            "/api/iptv/live/custom-categories",
            HttpMethod.Post,
            buildJsonObject {
                put("name", name)
                put("sort_order", sortOrder)
            },
        ),
    )

suspend fun RemoteConnection.updateLiveCustomCategory(id: Long, name: String? = null, sortOrder: Int? = null): LiveCustomCategory =
    decodeLiveCustomCategory(
        call(
            "/api/iptv/live/custom-categories/$id",
            HttpMethod.Patch,
            buildJsonObject {
                if (name != null) put("name", name)
                if (sortOrder != null) put("sort_order", sortOrder)
            },
        ),
    )

suspend fun RemoteConnection.deleteLiveCustomCategory(id: Long) {
    call("/api/iptv/live/custom-categories/$id", HttpMethod.Delete)
}

suspend fun RemoteConnection.setLiveCustomCategoryChannels(id: Long, channels: List<LiveCustomCategoryChannel>) {
    call(
        "/api/iptv/live/custom-categories/$id/channels",
        HttpMethod.Put,
        buildJsonObject {
            putJsonArray("channels") {
                channels.forEach { channel ->
                    addJsonObject {
                        put("source_id", channel.sourceId)
                        put("raw_channel_id", channel.rawChannelId)
                    }
                }
            }
        },
    )
}

suspend fun RemoteConnection.startLiveHealthCheck(
    sourceIds: List<String>? = null,
    categoryIds: List<String>? = null,
    limit: Int? = null,
    scope: String? = null,
): LiveHealthStatus = decodeLiveHealthStatus(
    call(
        "/api/iptv/live/health-check",
        HttpMethod.Post,
        buildJsonObject {
            if (sourceIds != null) putJsonArray("source_ids") { sourceIds.forEach(::add) }
            if (categoryIds != null) putJsonArray("category_ids") { categoryIds.forEach(::add) }
            if (limit != null) put("limit", limit)
            if (scope != null) put("scope", scope)
        },
    ),
)

suspend fun RemoteConnection.liveHealthStatus(): LiveHealthStatus =
    decodeLiveHealthStatus(call("/api/iptv/live/health-check"))

suspend fun RemoteConnection.cancelLiveHealthCheck(): LiveHealthStatus =
    decodeLiveHealthStatus(call("/api/iptv/live/health-check", HttpMethod.Delete))

suspend fun RemoteConnection.runLiveEpgHeal(apply: Boolean): LiveEpgHealResult =
    decodeLiveEpgHealResult(
        call("/api/iptv/live/epg-heal", HttpMethod.Post, buildJsonObject { put("apply", apply) }),
        applied = apply,
    )

suspend fun RemoteConnection.pinLiveEpg(channelId: String, epgId: String?) {
    call(
        "/api/iptv/live/epg-pin",
        HttpMethod.Put,
        buildJsonObject {
            put("channel_id", channelId)
            if (epgId != null) put("epg_id", epgId) else put("epg_id", JsonNull)
        },
    )
}
