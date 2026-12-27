package org.viptv.app.connection

import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import org.viptv.app.components.ShowBackgroundMemory
import org.viptv.app.components.showKinds
import org.viptv.app.state.PROGRESS_OF_UNKNOWN_LENGTH
import org.viptv.app.state.Revisions
import org.viptv.engine.wire.*

internal data class V4DiscoverySummary(
    val mediaTypes: List<String>,
    val calendarAvailable: Boolean,
    val discoveryAvailable: Boolean,
    val searchAvailable: Boolean,
    val homeGenres: List<String>,
    val movieControlsEtag: String? = null,
)

internal data class V4Home(val home: HomeSnapshot, val rowsBelow: Int?)

internal sealed interface V4SyncResult {
    data object Unchanged : V4SyncResult
    data class LibraryDelta(
        val revisions: Revisions,
        val continueCards: List<Card>,
        val continueHasMore: Boolean,
        val favoritesCards: List<Card>,
        val savedIds: List<MediaIdentity>,
        val preferences: PreferencesSnapshot?,
        val profileManagement: ProfileManagement?,
    ) : V4SyncResult
    data class FullDelta(
        val revisions: Revisions,
        val home: V4Home?,
        val preferences: PreferencesSnapshot?,
        val profileManagement: ProfileManagement?,
        val discoverySummary: V4DiscoverySummary?,
        val continueHasMore: Boolean?,
        val savedIds: List<MediaIdentity>?,
    ) : V4SyncResult
}

internal data class V4BrowseResult(
    val controls: DiscoveryControls?,
    val page: CatalogPage,
)

internal data class V4DetailResult(
    val detail: DetailRead,
    val recommendationsDeferred: Boolean,
    val isAnime: Boolean,
)

internal data class V4HomeRowsResult(
    val rows: List<HomeRow>,
    val nextOffset: Int?,
    val complete: Boolean,
)

private val v4Json = Json { ignoreUnknownKeys = true }

internal fun hydrateV4IdentityJson(raw: JsonObject): JsonObject = buildJsonObject {
    for ((k, v) in raw) {
        if (k == "episode" && v is JsonObject) {
            put(k, buildJsonObject {
                // Compact v4 identities omit the default "aired" order.
                if ("order" !in v) put("order", "aired")
                for ((ek, ev) in v) put(ek, ev)
            })
        } else {
            put(k, v)
        }
    }
    if ("ids" !in raw) put("ids", JsonArray(emptyList()))
}

internal fun hydrateV4CardJson(
    raw: JsonObject,
    origins: List<JsonObject>,
    backgrounds: ShowBackgroundMemory,
    parentFallback: JsonObject? = null,
): JsonObject = buildJsonObject {
    backgrounds.learnShowBackground(raw, parentFallback)
    for ((k, v) in raw) {
        when (k) {
            "identity" -> put(k, (v as? JsonObject)?.let(::hydrateV4IdentityJson) ?: v)
            "parent_identity" -> put(k, (v as? JsonObject)?.let(::hydrateV4IdentityJson) ?: v)
            "o" -> {
                val idx = (v as? JsonPrimitive)?.intOrNull
                if (idx != null && idx in origins.indices && "metadata_origin" !in raw) {
                    put("metadata_origin", origins[idx])
                }
            }
            else -> put(k, v)
        }
    }
    if ("badges" !in raw) put("badges", JsonArray(emptyList()))
    if ("resume_ms" in raw && "progress" !in raw) put("progress", PROGRESS_OF_UNKNOWN_LENGTH)
    if ("parent_identity" !in raw && parentFallback != null) {
        put("parent_identity", hydrateV4IdentityJson(parentFallback))
    }
}

private fun ShowBackgroundMemory.learnShowBackground(raw: JsonObject, parentFallback: JsonObject?) {
    fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    val identity = raw["identity"] as? JsonObject ?: return
    val parent = raw["parent_identity"] as? JsonObject ?: parentFallback
    val show = (parent ?: identity).text("id") ?: return
    raw.text("background")?.let { learn(show, it) }
    if (parent == null && identity["episode"] !is JsonObject && identity.text("kind") in showKinds)
        learn(show, raw.text("landscape"), certain = false)
}

private fun expandCompactControlsArray(raw: JsonElement?): JsonArray {
    val arr = raw as? JsonArray ?: return JsonArray(emptyList())
    return JsonArray(arr.mapNotNull { elem ->
        val obj = elem as? JsonObject ?: return@mapNotNull null
        buildJsonObject {
            for ((k, v) in obj) {
                if (k == "choices" && v is JsonArray) {
                    put("choices", JsonArray(v.mapNotNull { ch ->
                        when (ch) {
                            is JsonPrimitive -> buildJsonObject {
                                put("value", ch.content)
                                put("label", ch.content)
                            }
                            is JsonObject -> ch
                            else -> null
                        }
                    }))
                } else {
                    put(k, v)
                }
            }
        }
    })
}

internal fun hydrateV4Controls(raw: JsonObject): DiscoveryControls {
    val expanded = buildJsonObject {
        for ((k, v) in raw) {
            when (k) {
                "controls" -> put("controls", expandCompactControlsArray(v))
                "catalogs" -> {
                    val cats = (v as? JsonArray)?.mapNotNull { c ->
                        val co = c as? JsonObject ?: return@mapNotNull null
                        buildJsonObject {
                            for ((ck, cv) in co) {
                                if (ck == "controls") put("controls", expandCompactControlsArray(cv))
                                else put(ck, cv)
                            }
                        }
                    }.orEmpty()
                    put("catalogs", JsonArray(cats))
                }
                else -> put(k, v)
            }
        }
        if ("provider_id" !in raw) put("provider_id", "stremio")
        if ("filters" !in raw) {
            put("filters", buildJsonObject { put("availability", "Available") })
        }
    }
    return v4Json.decodeFromJsonElement(expanded)
}

internal fun parseV4DiscoverySummary(raw: JsonElement?): V4DiscoverySummary? {
    val obj = raw as? JsonObject ?: return null
    val types = obj["media_types"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
    val genres = obj["home_genres"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
    return V4DiscoverySummary(
        mediaTypes = types,
        calendarAvailable = obj["calendar_available"]?.jsonPrimitive?.booleanOrNull == true,
        discoveryAvailable = obj["discovery_available"]?.jsonPrimitive?.booleanOrNull != false,
        searchAvailable = obj["search_available"]?.jsonPrimitive?.booleanOrNull != false,
        homeGenres = genres,
        movieControlsEtag = obj["movie_controls_etag"]?.jsonPrimitive?.contentOrNull,
    )
}

internal fun parseSavedIdsToIdentities(raw: JsonElement?): List<MediaIdentity> =
    (raw as? JsonArray).orEmpty().mapNotNull { elem ->
        val token = (elem as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        val sep = token.indexOf(':')
        if (sep <= 0 || sep >= token.length - 1) return@mapNotNull null
        MediaIdentity(id = token.substring(sep + 1), kind = token.substring(0, sep), ids = emptyList())
    }

internal fun hydrateV4Row(raw: JsonObject, origins: List<JsonObject>, backgrounds: ShowBackgroundMemory): HomeRow {
    val cards = (raw["cards"] as? JsonArray).orEmpty().mapNotNull { el ->
        (el as? JsonObject)?.let { hydrateV4CardJson(it, origins, backgrounds) }
    }
    val hydrated = buildJsonObject {
        for ((k, v) in raw) {
            if (k == "cards") put("cards", JsonArray(cards))
            else put(k, v)
        }
        if ("provider_id" !in raw) put("provider_id", "stremio")
    }
    return v4Json.decodeFromJsonElement(hydrated)
}

internal fun hydrateV4HomeShell(shell: JsonObject, origins: List<JsonObject>, backgrounds: ShowBackgroundMemory): V4Home {
    val featured = (shell["featured"] as? JsonArray).orEmpty().mapNotNull { el ->
        (el as? JsonObject)?.let { v4Json.decodeFromJsonElement<Card>(hydrateV4CardJson(it, origins, backgrounds)) }
    }
    val rows = (shell["rows"] as? JsonArray).orEmpty().mapNotNull { el ->
        (el as? JsonObject)?.let { hydrateV4Row(it, origins, backgrounds) }
    }
    val scope = v4Json.decodeFromJsonElement<Scope>(shell.getValue("scope"))
    val revision = shell["revision"]?.jsonPrimitive?.longOrNull ?: 0L
    val complete = shell["complete"]?.jsonPrimitive?.booleanOrNull ?: true
    // A server that names no next row may still have more of them.
    val rowsBelow = if ("next_row_offset" in shell) shell["next_row_offset"]?.jsonPrimitive?.intOrNull else rows.size
    return V4Home(HomeSnapshot(
        scope = scope,
        revision = revision,
        hero = featured.firstOrNull(),
        featured = featured,
        rows = rows,
        complete = complete,
    ), rowsBelow)
}

internal fun HomeSnapshot.withRows(below: V4HomeRowsResult): HomeSnapshot {
    val shown = rows.mapTo(mutableSetOf()) { it.id }
    return copy(rows = rows + below.rows.filterNot { it.id in shown }, complete = below.complete)
}

private suspend fun RemoteConnection.wholeHome(profile: String, first: V4Home): V4Home {
    var read = first
    while (true) {
        val below = try { homeRowsV4(profile, read.rowsBelow ?: return read) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (error is RemoteFailure && (error.sessionExpired || error.status == 403)) throw error
                return read
            }
        read = V4Home(read.home.withRows(below), below.nextOffset)
    }
}

internal suspend fun RemoteConnection.bootstrapWholeHome(): Bootstrap {
    val value = bootstrap()
    val whole = wholeHome(value.selected ?: return value, V4Home(value.home ?: return value, value.rowsBelow))
    return value.copy(home = whole.home, rowsBelow = whole.rowsBelow)
}

internal suspend fun RemoteConnection.homeRowsV4(profile: String, offset: Int): V4HomeRowsResult {
    val value = call(
        "/api/v4/profiles/${profile.encodeURLPathPart()}/home/rows?offset=$offset&limit=8&cards_per_row=12&client=${if (browserSession) "web" else "desktop"}"
    ).jsonObject
    return runWorker {
        val origins = (value["origins"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val rows = (value["rows"] as? JsonArray).orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.let { hydrateV4Row(it, origins, backgrounds) }
        }
        V4HomeRowsResult(
            rows = rows,
            nextOffset = value["next_offset"]?.jsonPrimitive?.intOrNull?.takeIf { it > offset },
            complete = value["complete"]?.jsonPrimitive?.booleanOrNull ?: true,
        )
    }
}

internal suspend fun RemoteConnection.syncV4(profile: String, known: Revisions?): V4SyncResult {
    val params = buildList {
        known?.forEach { (k, v) -> add("${k.encodeURLParameter()}=${v.encodeURLParameter()}") }
        add("client=${if (browserSession) "web" else "desktop"}")
    }.joinToString("&")
    val (status, body) = exchange("/api/v4/profiles/${profile.encodeURLPathPart()}/sync?$params", HttpMethod.Get)
    if (status == 204) return V4SyncResult.Unchanged
    if (status !in 200..299) {
        throw RemoteFailure(status, if (status == 401) "Sign in to continue." else "The server could not complete this request.", sessionExpired = status == 401)
    }
    val answer = runWorker {
        val value = v4Json.parseToJsonElement(body).resolveRemoteImages(origin).decodeProviderText().jsonObject
        val origins = (value["origins"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val revisions = parseRevisions(value["revisions"]) ?: emptyMap()
        val prefs = value["preferences"]?.takeUnless { it is JsonNull }?.let { v4Json.decodeFromJsonElement<PreferencesSnapshot>(it) }
        val pm = value["profile_management"]?.takeUnless { it is JsonNull }?.let { v4Json.decodeFromJsonElement<ProfileManagement>(it).servedFrom(origin) }
        if ("continue_cards" in value && "home_shell" !in value) {
            val cont = (value["continue_cards"] as? JsonArray).orEmpty().mapNotNull { el ->
                (el as? JsonObject)?.let { v4Json.decodeFromJsonElement<Card>(hydrateV4CardJson(it, origins, backgrounds)) }
            }
            val favs = (value["favorites_cards"] as? JsonArray).orEmpty().mapNotNull { el ->
                (el as? JsonObject)?.let { v4Json.decodeFromJsonElement<Card>(hydrateV4CardJson(it, origins, backgrounds)) }
            }
            val hasMore = value["continue_has_more"]?.jsonPrimitive?.booleanOrNull ?: false
            v4ContinueHasMore[profile] = hasMore
            V4SyncResult.LibraryDelta(
                revisions = revisions,
                continueCards = cont,
                continueHasMore = hasMore,
                favoritesCards = favs,
                savedIds = parseSavedIdsToIdentities(value["saved_ids"]),
                preferences = prefs,
                profileManagement = pm,
            )
        } else {
            val home = (value["home_shell"] as? JsonObject)?.let { hydrateV4HomeShell(it, origins, backgrounds) }
            val ds = parseV4DiscoverySummary(value["discovery_summary"])
            if (ds != null) v4DiscoverySummary = ds
            val hasMore = value["continue_has_more"]?.jsonPrimitive?.booleanOrNull
            if (hasMore != null) v4ContinueHasMore[profile] = hasMore
            V4SyncResult.FullDelta(
                revisions = revisions,
                home = home,
                preferences = prefs,
                profileManagement = pm,
                discoverySummary = ds,
                continueHasMore = hasMore,
                savedIds = value["saved_ids"]?.let(::parseSavedIdsToIdentities),
            )
        }
    }
    return if (answer is V4SyncResult.FullDelta) answer.copy(home = answer.home?.let { wholeHome(profile, it) }) else answer
}

internal suspend fun RemoteConnection.browseV4(profile: String, query: BrowseQuery): V4BrowseResult {
    val cached = v4ControlsCache[query.type]
    val params = linkedMapOf(
        "type" to query.type,
        "skip" to query.skip.toString(),
        "client" to if (browserSession) "web" else "desktop",
    )
    query.catalog?.let { params["catalog"] = it }
    query.addon_id?.let { params["addon_id"] = it.toString() }
    query.genre?.let { params["genre"] = it }
    if (query.extras.isNotEmpty()) params["extras"] = Json.encodeToString(query.extras)
    if (query.values.isNotEmpty()) params["values"] = Json.encodeToString(query.values)
    cached?.first?.let { params["controls_etag"] = it }

    val value = call(
        "/api/v4/profiles/${profile.encodeURLPathPart()}/browse?" +
            params.entries.joinToString("&") { "${it.key}=${it.value.encodeURLParameter()}" }
    ).jsonObject
    return runWorker {
        val etag = value["controls_etag"]?.jsonPrimitive?.contentOrNull
        val controls = (value["controls"] as? JsonObject)?.let { raw ->
            val hydrated = hydrateV4Controls(raw)
            if (etag != null) v4ControlsCache[query.type] = etag to hydrated
            hydrated
        } ?: cached?.second
        val origins = (value["origins"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val cards = (value["cards"] as? JsonArray).orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.let { v4Json.decodeFromJsonElement<Card>(hydrateV4CardJson(it, origins, backgrounds)) }
        }
        val failures = value["failures"]?.takeUnless { it is JsonNull }?.let {
            v4Json.decodeFromJsonElement<List<AddonFailure>>(it)
        }.orEmpty()
        V4BrowseResult(
            controls = controls,
            page = CatalogPage(
                cards = cards,
                next_cursor = value["next_cursor"]?.jsonPrimitive?.contentOrNull,
                complete = value["complete"]?.jsonPrimitive?.booleanOrNull ?: true,
                failures = failures,
            ),
        )
    }
}

internal suspend fun RemoteConnection.detailV4(
    profile: String,
    card: Card,
    offset: Int = 0,
    limit: Int = 48,
): V4DetailResult {
    val identity = card.parent_identity ?: card.identity
    val expected = if (card.parent_identity == null) card else card.copy(identity = identity, parent_identity = null)
    val parameters = mutableListOf<String>()
    if (offset != 0 || limit != 48) parameters += "offset=$offset&limit=$limit"
    val provider = card.provider_id
    if (provider == "simkl" || provider == "stremio" || provider == "iptv") parameters += "provider_id=$provider"
    else provider.removePrefix("addon:").takeIf { provider.startsWith("addon:") }?.toLongOrNull()?.takeIf { it > 0 }?.let {
        parameters += "provider_id=stremio&addon_id=$it"
    } ?: provider.removePrefix("iptv:").takeIf { provider.startsWith("iptv:") }?.toLongOrNull()?.takeIf { it > 0 }?.let {
        parameters += "provider_id=iptv"
    }
    expected.metadata_origin?.let { origin ->
        parameters += "metadata_origin=${Json.encodeToString(origin).encodeURLParameter()}"
        parameters += "card=${Json.encodeToString(expected.lookupSelector()).encodeURLParameter()}"
    }
    val qs = parameters.takeIf { it.isNotEmpty() }?.joinToString("&", prefix = "?") ?: ""
    val value = call(
        "/api/v4/profiles/${profile.encodeURLPathPart()}/detail/${identity.kind.encodeURLPathPart()}/${identity.id.encodeURLPathPart()}$qs"
    ).jsonObject
    return runWorker {
        val origins = (value["origins"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val itemObj = hydrateV4CardJson(value.getValue("item").jsonObject, origins, backgrounds)
        val parentIdObj = itemObj["identity"] as? JsonObject
        val episodes = (value["episodes"] as? JsonArray).orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.let { hydrateV4CardJson(it, origins, backgrounds, parentFallback = parentIdObj) }
        }
        val recs = (value["recommendations"] as? JsonArray).orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.let { hydrateV4CardJson(it, origins, backgrounds) }
        }
        val hydratedDetail = buildJsonObject {
            put("item", itemObj)
            put("episodes", JsonArray(episodes))
            put("recommendations", JsonArray(recs))
            value["seasons"]?.let { put("seasons", it) }
            value["next_cursor"]?.let { put("next_cursor", it) }
            value["failures"]?.let { put("failures", it) }
        }
        val snapshot = v4Json.decodeFromJsonElement<DetailSnapshot>(hydratedDetail)
        val focusSeason = value["focus_season"]?.jsonPrimitive?.longOrNull
        val focusEpisode = value["focus_episode"]?.jsonPrimitive?.longOrNull
        val focus = if (focusSeason != null || focusEpisode != null) DetailFocus(focusSeason, focusEpisode) else null
        V4DetailResult(
            detail = DetailRead(snapshot, focus),
            recommendationsDeferred = value["recommendations_deferred"]?.jsonPrimitive?.booleanOrNull == true,
            isAnime = value["is_anime"]?.jsonPrimitive?.booleanOrNull == true,
        )
    }
}

internal suspend fun RemoteConnection.detailRecommendationsV4(profile: String, card: Card): List<Card> {
    val identity = card.parent_identity ?: card.identity
    val expected = if (card.parent_identity == null) card else card.copy(identity = identity, parent_identity = null)
    val parameters = mutableListOf<String>()
    expected.metadata_origin?.let { origin ->
        parameters += "metadata_origin=${Json.encodeToString(origin).encodeURLParameter()}"
        parameters += "card=${Json.encodeToString(expected.lookupSelector()).encodeURLParameter()}"
    }
    val qs = parameters.takeIf { it.isNotEmpty() }?.joinToString("&", prefix = "?") ?: ""
    val value = call(
        "/api/v4/profiles/${profile.encodeURLPathPart()}/detail/${identity.kind.encodeURLPathPart()}/${identity.id.encodeURLPathPart()}/recommendations$qs"
    ).jsonObject
    return runWorker {
        val origins = (value["origins"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        (value["cards"] as? JsonArray).orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.let { v4Json.decodeFromJsonElement<Card>(hydrateV4CardJson(it, origins, backgrounds)) }
        }
    }
}

internal suspend fun RemoteConnection.historyV4(profile: String): List<HistoryDisplay> {
    val result = mutableListOf<HistoryDisplay>()
    var offset = 0
    do {
        val value = call("/api/v4/profiles/${profile.encodeURLPathPart()}/history?limit=100&offset=$offset").jsonObject
        val page = runWorker {
            val origins = (value["origins"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            (value["entries"] as? JsonArray).orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val cardObj = (obj["card"] as? JsonObject)?.let { hydrateV4CardJson(it, origins, backgrounds) } ?: return@mapNotNull null
                val card = v4Json.decodeFromJsonElement<Card>(cardObj)
                val updated = obj["updated_at_millis"]?.jsonPrimitive?.longOrNull ?: 0L
                val completed = obj["completed_at_millis"]?.jsonPrimitive?.longOrNull
                HistoryDisplay(
                    entry = HistoryEntry(card, updated, completed, episode_title = obj["episode_title"]?.jsonPrimitive?.contentOrNull),
                    dayLabel = historyDayLabel(updated),
                    position = obj["position"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                    duration = obj["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                    watched = obj["watched"]?.jsonPrimitive?.booleanOrNull ?: false,
                    resumeActive = obj["resume_active"]?.jsonPrimitive?.booleanOrNull ?: false,
                    completionOnly = obj["completion_only"]?.jsonPrimitive?.booleanOrNull ?: false,
                    watchDateKnown = obj["watch_date_known"]?.jsonPrimitive?.booleanOrNull ?: true,
                )
            }
        }
        result += page
        offset += page.size
    } while (page.size == 100)
    return result
}
