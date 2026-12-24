package org.viptv.app.updates

import io.ktor.http.Url
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

@Serializable
data class UpdateFeed(
    @SerialName("version_code") val versionCode: Long,
    @SerialName("version_name") val versionName: String,
    val url: String,
    val sha256: String,
    val size: Long,
    val notes: String? = null,
    @SerialName("min_supported_version_code") val minSupportedVersionCode: Long? = null,
    val kind: String? = null,
    @Transient val apks: Map<String, UpdateApk> = emptyMap(),
)

data class UpdateApk(val url: String, val sha256: String, val size: Long)

class UpdateFeedException(message: String, val missing: Boolean = false) : Exception(message)

data class UpdateFeeds(val server: String?, val builtIn: String? = null) {
    val urls: List<String> = listOfNotNull(server, builtIn).distinct()
}

data class BuildFeeds(val override: String? = null, val builtIn: String? = null, val path: String = UPDATE_FEED_PATH) {
    fun withServer(origin: String?) = UpdateFeeds(
        server = override.given() ?: origin?.trimEnd('/').given()?.let { it + path },
        builtIn = builtIn.given())

    private fun String?.given() = this?.trim()?.takeIf { it.isNotEmpty() }
}

const val UPDATE_FEED_PATH = "/updates/android/update.json"

fun desktopUpdateFeedPath(slug: String) = "/updates/desktop/$slug/update.json"

private const val MAX_APK_BYTES = 1L shl 30
private val sha256Hex = Regex("[0-9a-fA-F]{64}")
private val feedJson = Json { ignoreUnknownKeys = true }

fun parseUpdateFeed(text: String, feedUrl: String): UpdateFeed {
    if (!text.trimStart().startsWith("{")) throw UpdateFeedException("No update feed at $feedUrl", missing = true)
    val feed = try {
        feedJson.decodeFromString(UpdateFeed.serializer(), text)
    } catch (error: SerializationException) {
        throw UpdateFeedException("Malformed update feed: ${error.message?.lineSequence()?.firstOrNull().orEmpty()}")
    } catch (error: IllegalArgumentException) {
        throw UpdateFeedException("Malformed update feed")
    }
    fun require(valid: Boolean, problem: String) { if (!valid) throw UpdateFeedException(problem) }
    require(feed.versionCode > 0, "Invalid version_code ${feed.versionCode}")
    require(feed.versionName.isNotBlank(), "Missing version_name")
    require(sha256Hex.matches(feed.sha256), "Invalid sha256")
    require(feed.size in 1..MAX_APK_BYTES, "Invalid size ${feed.size}")
    require(feed.minSupportedVersionCode == null || feed.minSupportedVersionCode > 0, "Invalid min_supported_version_code")
    require(feed.url.isNotBlank(), "Missing url")
    val absolute = resolveUpdateUrl(feedUrl, feed.url.trim())
    require(isAllowedUpdateUrl(absolute), "Update url must be https: ${feed.url}")
    return feed.copy(url = absolute, sha256 = feed.sha256.lowercase(), apks = parseUpdateApks(text, feedUrl))
}

// Lenient by contract: a malformed or partial apks map drops bad entries and falls back to the universal file.
private fun parseUpdateApks(text: String, feedUrl: String): Map<String, UpdateApk> {
    val entries = try {
        (feedJson.parseToJsonElement(text) as? JsonObject)?.get("apks") as? JsonObject
    } catch (_: Exception) {
        null
    } ?: return emptyMap()
    val apks = LinkedHashMap<String, UpdateApk>()
    for ((abi, element) in entries) {
        val entry = element as? JsonObject ?: continue
        val rawUrl = (entry["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val url = resolveUpdateUrl(feedUrl, rawUrl)
        if (!isAllowedUpdateUrl(url)) continue
        val sha = (entry["sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
        if (!sha256Hex.matches(sha)) continue
        val size = (entry["size"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: continue
        if (size !in 1..MAX_APK_BYTES) continue
        apks[abi] = UpdateApk(url, sha.lowercase(), size)
    }
    return apks
}

fun UpdateFeed.forAbis(supportedAbis: List<String>): UpdateFeed {
    val apk = supportedAbis.firstNotNullOfOrNull(apks::get) ?: return copy(apks = emptyMap())
    return copy(url = apk.url, sha256 = apk.sha256, size = apk.size, apks = emptyMap())
}

// HTTPS only; plain HTTP is allowed for a loopback feed behind `adb reverse`.
internal fun isAllowedUpdateUrl(url: String): Boolean {
    val parsed = try { Url(url) } catch (_: Exception) { return false }
    // Ktor fills in defaults for strings that are not URLs: require the scheme to be really there.
    if (!url.lowercase().startsWith(parsed.protocol.name + "://") || parsed.host.isEmpty()) return false
    return when (parsed.protocol.name) {
        "https" -> true
        "http" -> parsed.host == "127.0.0.1" || parsed.host.equals("localhost", ignoreCase = true)
        else -> false
    }
}

internal fun resolveUpdateUrl(base: String, reference: String): String {
    if (Regex("^[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(reference)) return reference
    val scheme = base.substringBefore("://", "")
    val rest = base.substringAfter("://")
    val origin = "$scheme://" + rest.substringBefore('/')
    return when {
        reference.startsWith("//") -> "$scheme:$reference"
        reference.startsWith("/") -> origin + reference
        else -> base.substringBefore('?').substringBeforeLast('/') + "/" + reference
    }
}
