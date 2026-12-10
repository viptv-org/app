package org.viptv.app.connection

import io.ktor.http.*
import kotlinx.serialization.json.*
import org.viptv.engine.wire.LiveGuide
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveQuery
import org.viptv.engine.wire.SourceCandidate

private val liveCodec = Json { ignoreUnknownKeys = true }

suspend fun RemoteConnection.liveChannels(profile: String, query: LiveQuery): LivePage = liveChannelPage(profile, query).page

internal class NumberedLivePage(val page: LivePage, val numbers: Map<String, Long> = emptyMap())

internal suspend fun RemoteConnection.liveChannelPage(profile: String, query: LiveQuery): NumberedLivePage {
    val parameters = buildList {
        add("offset=${query.offset}")
        query.limit?.let { add("limit=$it") }
        query.connection_id?.let { add("connection_id=${it.encodeURLParameter()}") }
        query.group_id?.let { add("group_id=${it.encodeURLParameter()}") }
        query.search?.let { add("search=${it.encodeURLParameter()}") }
    }
    val body = call("/api/profiles/${profile.encodeURLPathPart()}/live/channels?${parameters.joinToString("&")}")
    val numbers = (body as? JsonObject)?.get("channels")?.let { it as? JsonArray }.orEmpty().mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        val id = row["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val number = row["number"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 } ?: return@mapNotNull null
        id to number
    }.toMap()
    return NumberedLivePage(liveCodec.decodeFromJsonElement(body), numbers)
}

internal fun interface LiveGuideSource {
    suspend fun guides(profile: String, channels: List<String>): Map<String, LiveGuide>
}

internal fun perChannelLiveGuides(remote: RemoteConnection?, device: LocalConnection?) = LiveGuideSource { profile, channels ->
    buildMap {
        for (channel in channels) {
            val guide = try { device?.liveGuide(profile, channel) ?: remote?.liveGuide(profile, channel) ?: continue }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { continue }
            if (guide.channel_id == channel) put(channel, guide)
        }
    }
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

suspend fun RemoteConnection.liveSources(profile: String, channel: String): List<SourceCandidate> {
    val page = call("/api/profiles/${profile.encodeURLPathPart()}/live/${channel.encodeURLPathPart()}/sources",
        HttpMethod.Post, buildJsonObject {}).jsonObject
    return page.getValue("streams").jsonArray.map { element ->
        val row = element.jsonObject
        SourceCandidate(row.getValue("id").jsonPrimitive.content, row["provider_id"]?.jsonPrimitive?.contentOrNull ?: "server",
            row["label"]?.jsonPrimitive?.contentOrNull ?: row["name"]?.jsonPrimitive?.contentOrNull ?: "Live source",
            detail = row["detail"]?.jsonPrimitive?.contentOrNull, quality_height = row["quality_height"]?.jsonPrimitive?.longOrNull,
            audio_languages = row["audio_languages"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull })
            .withReleaseFacts(row)
    }
}
