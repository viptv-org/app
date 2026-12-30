package org.viptv.app.connection

import io.ktor.http.*
import kotlinx.serialization.json.*

data class XtreamScopes(val enabled: Boolean = true, val live: Boolean = true, val movies: Boolean = true,
    val series: Boolean = true, val filterAdult: Boolean = true) {
    val contentEnabled: Boolean get() = live || movies || series
}

data class XtreamRefreshCounts(val live: Long = 0, val vod: Long = 0, val series: Long = 0) {
    val total: Long get() = live + vod + series
}

data class XtreamRefresh(val state: String, val error: String?, val finishedAt: String? = null,
    val nextAt: String? = null, val counts: XtreamRefreshCounts? = null) {
    val running: Boolean get() = state == "queued" || state == "running"
}

data class XtreamAccountInfo(val status: String? = null, val expDate: String? = null, val isTrial: Boolean? = null,
    val activeCons: Int? = null, val maxConnections: Int? = null, val createdAt: String? = null,
    val allowedOutputFormats: List<String> = emptyList(), val serverHost: String? = null,
    val serverProtocol: String? = null, val serverTimezone: String? = null, val checkedAt: String? = null) {
    val hasDetails: Boolean
        get() = status != null || expDate != null || isTrial != null || activeCons != null || maxConnections != null ||
            createdAt != null || allowedOutputFormats.isNotEmpty() || serverHost != null || serverProtocol != null ||
            serverTimezone != null || checkedAt != null
}

data class XtreamConnection(val id: Long, val name: String, val scopes: XtreamScopes,
    val credentialsEncrypted: Boolean, val refresh: XtreamRefresh, val filterAdult: Boolean = true,
    val maxConnections: Int? = null, val accountInfo: XtreamAccountInfo? = null)

internal const val xtreamReadOnly = "Only the account owner can change connections."

internal fun xtreamFailureMessage(code: String): String? = when (code) {
    "provider_credentials_rejected" -> "The provider rejected this login. Check the username, password and subscription."
    "provider_already_configured" -> "This provider login is already in your account."
    "too_many_providers" -> "This account has reached its limit of 64 connections."
    "invalid_provider_configuration" -> "Check the name, server address, username and password."
    "invalid_provider_endpoint", "provider_private_destination" -> "Use a public HTTP or HTTPS server address."
    "provider_not_found" -> "This connection is no longer in your account."
    "provider_encryption_required" -> "This connection needs the server operator's migration before it can be changed here."
    "provider_checks_busy" -> "Another connection check is running. Try again shortly."
    "provider_rate_limited" -> "The provider is limiting requests. Wait and try again."
    "provider_timeout" -> "The provider took too long to respond. Try again."
    "provider_connection_limit" -> "The provider's connection limit is reached. Close a stream and try again."
    "provider_dns_unavailable" -> "Your server could not resolve the provider hostname. Check the spelling in Server URL and try again."
    "provider_unavailable", "provider_response_interrupted" -> "The provider could not be reached. Try again."
    "provider_protocol_invalid", "provider_response_too_large" -> "The provider returned an unexpected response."
    "secret_store_not_configured" -> "This server cannot store credentials, so connections cannot be changed here."
    "catalog_unavailable" -> "This connection has no enabled content to sync."
    "source_configuration_changed" -> "This connection changed while saving. Refresh the list and try again."
    "invalid_catalog_query", "invalid_cursor" -> "Refresh the list and try again."
    else -> null
}

private fun xtreamInvalid(): RemoteFailure =
    RemoteFailure(502, "The server returned invalid connection settings. Try again or update the server.")

private fun xtreamFailure(failure: RemoteFailure): RemoteFailure =
    failure.code?.let { xtreamFailureMessage(it) }?.let { RemoteFailure(failure.status, it, failure.code) } ?: failure

private suspend fun RemoteConnection.xtreamCall(path: String, method: HttpMethod = HttpMethod.Get,
    body: JsonElement? = null): JsonElement = try { call(path, method, body) }
    catch (failure: RemoteFailure) { throw xtreamFailure(failure) }

private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

private fun JsonObject.bool(key: String): Boolean? = this[key]?.jsonPrimitive?.booleanOrNull

private fun JsonObject.int(key: String): Int? = this[key]?.jsonPrimitive?.let { if (it.isString) it.contentOrNull?.toIntOrNull()
    else it.intOrNull }

private fun JsonObject.long(key: String): Long? = this[key]?.jsonPrimitive?.let { if (it.isString) it.contentOrNull?.toLongOrNull()
    else it.longOrNull }

private fun JsonObject.flag(key: String, fallback: Boolean): Boolean = bool(key) ?: fallback

private fun xtreamCounts(value: JsonElement?): XtreamRefreshCounts? {
    val row = value as? JsonObject ?: return null
    val live = row.long("live") ?: row.long("live_count") ?: 0
    val vod = row.long("vod") ?: row.long("movies") ?: row.long("vod_count") ?: 0
    val series = row.long("series") ?: row.long("series_count") ?: 0
    return XtreamRefreshCounts(live, vod, series)
}

private fun xtreamAccountInfo(value: JsonElement?): XtreamAccountInfo? {
    val row = value as? JsonObject ?: return null
    val formats = (row["allowed_output_formats"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
        ?: row.string("allowed_output_formats")?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
        ?: emptyList()
    val info = XtreamAccountInfo(
        status = row.string("status"),
        expDate = row.string("exp_date") ?: row.string("expiration") ?: row.string("expires_at"),
        isTrial = row.bool("is_trial"),
        activeCons = row.int("active_cons"),
        maxConnections = row.int("max_connections"),
        createdAt = row.string("created_at"),
        allowedOutputFormats = formats,
        serverHost = row.string("server_host") ?: row.string("host"),
        serverProtocol = row.string("server_protocol") ?: row.string("protocol"),
        serverTimezone = row.string("server_timezone") ?: row.string("timezone"),
        checkedAt = row.string("checked_at"),
    )
    return info.takeIf { it.hasDetails }
}

private fun xtreamRefresh(value: JsonElement): XtreamRefresh {
    val row = value as? JsonObject ?: throw xtreamInvalid()
    return XtreamRefresh(
        state = row.string("state") ?: throw xtreamInvalid(),
        error = row.string("error"),
        finishedAt = row.string("finished_at"),
        nextAt = row.string("next_at"),
        counts = xtreamCounts(row["counts"] ?: row["catalog_counts"]),
    )
}

private fun xtreamConnection(value: JsonElement): XtreamConnection {
    val row = value as? JsonObject ?: throw xtreamInvalid()
    val id = row.long("id") ?: throw xtreamInvalid()
    val name = row.string("name") ?: throw xtreamInvalid()
    fun flag(key: String) = row.bool(key) ?: throw xtreamInvalid()
    val refresh = when (val raw = row["refresh"]) {
        is JsonObject -> xtreamRefresh(raw)
        null, is JsonNull -> XtreamRefresh("idle", null)
        else -> throw xtreamInvalid()
    }
    val filterAdult = row.flag("filter_adult", true)
    val maxConnections = row.int("max_connections") ?: xtreamAccountInfo(row["account_info"])?.maxConnections
    return XtreamConnection(
        id = id,
        name = name,
        scopes = XtreamScopes(flag("enabled"), flag("enable_live"), flag("enable_movies"), flag("enable_series"), filterAdult),
        credentialsEncrypted = flag("credentials_encrypted"),
        refresh = refresh,
        filterAdult = filterAdult,
        maxConnections = maxConnections,
        accountInfo = xtreamAccountInfo(row["account_info"]),
    )
}

private fun XtreamScopes.body(): JsonObject = buildJsonObject {
    put("enabled", enabled)
    put("enable_live", live)
    put("enable_movies", movies)
    put("enable_series", series)
    put("filter_adult", filterAdult)
}

internal suspend fun RemoteConnection.xtreamConnections(): List<XtreamConnection> {
    val items = xtreamCall("/api/iptv/connections?limit=200").jsonObject["items"]?.jsonArray ?: throw xtreamInvalid()
    return items.map(::xtreamConnection)
}

internal suspend fun RemoteConnection.xtreamDefaultLive(): Long? =
    xtreamCall("/api/iptv/live-default").jsonObject["catalog_id"]?.jsonPrimitive?.longOrNull

internal suspend fun RemoteConnection.createXtreamConnection(name: String, url: String, username: String,
    password: String, scopes: XtreamScopes): XtreamConnection = xtreamConnection(xtreamCall("/api/iptv/connections",
    HttpMethod.Post, buildJsonObject {
        put("name", name)
        put("url", url)
        put("username", username)
        put("password", password)
        scopes.body().forEach { (key, value) -> put(key, value) }
    }))

internal suspend fun RemoteConnection.updateXtreamConnection(id: Long, name: String,
    scopes: XtreamScopes): XtreamConnection = xtreamConnection(xtreamCall("/api/iptv/connections/$id",
    HttpMethod.Patch, buildJsonObject {
        put("name", name)
        scopes.body().forEach { (key, value) -> put(key, value) }
    }))

internal suspend fun RemoteConnection.replaceXtreamPassword(id: Long, password: String): XtreamConnection =
    xtreamConnection(xtreamCall("/api/iptv/connections/$id/credentials", HttpMethod.Put,
        buildJsonObject { put("password", password) }))

internal suspend fun RemoteConnection.syncXtreamConnection(id: Long): XtreamRefresh =
    xtreamRefresh(xtreamCall("/api/iptv/connections/$id/refresh", HttpMethod.Post))

internal suspend fun RemoteConnection.checkXtreamConnection(id: Long): XtreamConnection {
    val response = xtreamCall("/api/iptv/connections/$id/check", HttpMethod.Post)
    val row = response as? JsonObject ?: throw xtreamInvalid()
    val connection = row["connection"] ?: row.takeIf { it["id"] != null } ?: throw xtreamInvalid()
    val parsed = xtreamConnection(connection)
    val info = xtreamAccountInfo(row["account_info"]) ?: parsed.accountInfo ?: return parsed
    return parsed.copy(accountInfo = info, maxConnections = parsed.maxConnections ?: info.maxConnections)
}

internal suspend fun RemoteConnection.setXtreamDefaultLive(id: Long): Long =
    xtreamCall("/api/iptv/live-default", HttpMethod.Put, buildJsonObject { put("catalog_id", id) })
        .jsonObject["catalog_id"]?.jsonPrimitive?.longOrNull ?: throw xtreamInvalid()

internal suspend fun RemoteConnection.deleteXtreamConnection(id: Long) {
    xtreamCall("/api/iptv/connections/$id", HttpMethod.Delete)
}
