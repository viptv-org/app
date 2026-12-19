package org.viptv.app.connection

import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import org.viptv.engine.wire.LiveGuide
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveQuery
import org.viptv.engine.wire.SourceCandidate

private val liveCodec = Json { ignoreUnknownKeys = true }

suspend fun RemoteConnection.liveChannels(profile: String, query: LiveQuery): LivePage {
    val parameters = buildList {
        add("offset=${query.offset}")
        query.limit?.let { add("limit=$it") }
        query.connection_id?.let { add("connection_id=${it.encodeURLParameter()}") }
        query.group_id?.let { add("group_id=${it.encodeURLParameter()}") }
        query.search?.let { add("search=${it.encodeURLParameter()}") }
    }
    return liveCodec.decodeFromJsonElement(call("/api/profiles/${profile.encodeURLPathPart()}/live/channels?${parameters.joinToString("&")}"))
}

internal class LiveGuideLookup(val guides: Map<String, LiveGuide>, val failures: Map<String, RemoteFailure> = emptyMap())

internal fun interface LiveGuideSource {
    suspend fun guides(profile: String, channels: List<String>): LiveGuideLookup
}

private const val LiveGuideConcurrency = 4

private class ChannelGuide(val channel: String, val guide: LiveGuide? = null, val failure: RemoteFailure? = null)

internal fun perChannelLiveGuides(remote: RemoteConnection?, device: LocalConnection?) = LiveGuideSource { profile, channels ->
    val permits = Semaphore(LiveGuideConcurrency)
    val results = coroutineScope {
        channels.map { channel ->
            async {
                permits.withPermit {
                    try {
                        val fetched = retryLiveWarming { device?.liveGuide(profile, channel) ?: remote?.liveGuide(profile, channel) }
                        ChannelGuide(channel, fetched)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: RemoteFailure) {
                        if (failure.status == 401) throw failure
                        ChannelGuide(channel, failure = failure)
                    } catch (_: Exception) { ChannelGuide(channel) }
                }
            }
        }.awaitAll()
    }
    val guides = results.mapNotNull { result -> result.guide?.takeIf { it.channel_id == result.channel }?.let { result.channel to it } }.toMap()
    val failures = results.mapNotNull { result -> result.failure?.let { result.channel to it } }.toMap()
    LiveGuideLookup(guides, failures)
}

suspend fun RemoteConnection.liveGuide(profile: String, channel: String): LiveGuide =
    liveCodec.decodeFromJsonElement(call("/api/profiles/${profile.encodeURLPathPart()}/live/${channel.encodeURLPathPart()}/guide"))

suspend fun RemoteConnection.liveGuides(profile: String, channels: List<String>, fromSeconds: Long, toSeconds: Long): List<LiveGuide> {
    val body = buildJsonObject {
        putJsonArray("channel_ids") { channels.forEach { add(it) } }
        put("from", fromSeconds); put("to", toSeconds)
    }
    val page = call("/api/profiles/${profile.encodeURLPathPart()}/live/guides", HttpMethod.Post, body).jsonObject
    return page.getValue("guides").jsonArray.map { liveCodec.decodeFromJsonElement(it) }
}

private val liveSourceCodec = Json { ignoreUnknownKeys = true }

private fun liveQualityHeight(label: String?): Long? = when (label?.trim()?.uppercase()) {
    "4K", "UHD", "2160P" -> 2160L
    "FHD", "1080P" -> 1080L
    "HD", "720P" -> 720L
    "SD", "480P" -> 480L
    else -> null
}

suspend fun RemoteConnection.liveSources(profile: String, channel: String): List<SourceCandidate> {
    val page = call("/api/profiles/${profile.encodeURLPathPart()}/live/${channel.encodeURLPathPart()}/sources",
        HttpMethod.Post, buildJsonObject {}).jsonObject
    return page.getValue("streams").jsonArray.map { element ->
        val row = element.jsonObject
        val providerId = row["provider_id"]?.jsonPrimitive?.contentOrNull
            ?: row["source_addon_id"]?.jsonPrimitive?.contentOrNull
            ?: row["source_id"]?.jsonPrimitive?.contentOrNull
            ?: "server"
        val sourceName = row["source_name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val qualityText = row["quality"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val parsedPresentation = row["presentation"]?.takeUnless { it is JsonNull }?.let {
            runCatching { liveSourceCodec.decodeFromJsonElement<org.viptv.engine.wire.SourcePresentation>(it) }.getOrNull()
        }
        val presentation = when {
            parsedPresentation != null -> parsedPresentation.copy(
                provider_name = parsedPresentation.provider_name?.takeIf { it.isNotBlank() } ?: sourceName,
                source_id = parsedPresentation.source_id?.takeIf { it.isNotBlank() } ?: providerId.takeUnless { it == "server" },
                quality = parsedPresentation.quality?.takeIf { it.isNotBlank() } ?: qualityText,
            )
            sourceName != null || qualityText != null -> org.viptv.engine.wire.SourcePresentation(
                provider_name = sourceName,
                source_id = providerId.takeUnless { it == "server" },
                quality = qualityText,
            )
            else -> null
        }
        val rawDetail = row["detail"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: row["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val health = row["health"]?.jsonPrimitive?.contentOrNull
        val detail = when {
            health == "dead" && rawDetail != null -> "Offline · $rawDetail"
            health == "dead" -> "Offline"
            else -> rawDetail
        }
        SourceCandidate(
            id = row.getValue("id").jsonPrimitive.content,
            provider_id = providerId,
            label = row["label"]?.jsonPrimitive?.contentOrNull ?: row["name"]?.jsonPrimitive?.contentOrNull ?: "Live source",
            detail = detail,
            quality_height = row["quality_height"]?.jsonPrimitive?.longOrNull ?: liveQualityHeight(qualityText),
            audio_languages = row["audio_languages"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull },
            presentation = presentation,
            source_fingerprint = row["source_fingerprint"]?.jsonPrimitive?.contentOrNull,
        ).withReleaseFacts(row)
    }
}
