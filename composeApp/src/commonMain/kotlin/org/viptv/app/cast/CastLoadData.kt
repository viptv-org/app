package org.viptv.app.cast

import kotlinx.serialization.json.*
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.connection.subtitleEdge
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.PlaybackRecord

internal class CastLoadFacts(
    val playbackId: String,
    val castToken: String,
    val live: Boolean,
    val target: CastTarget,
    val profile: Profile?,
    val origin: String,
    val senderName: String,
    val artwork: JsonObject?,
    val preferences: ProfilePreferences,
    val renewSeconds: Long,
    val profileId: String,
    val server: ServerIdentity,
    val timelineOffsetMillis: Long = 0,
)

private val wireJson = Json { encodeDefaults = false; explicitNulls = false }

internal fun castCustomData(facts: CastLoadFacts): JsonObject = buildJsonObject {
    val card = facts.target.card
    put("playback_id", facts.playbackId)
    put("cast_token", facts.castToken)
    put("live", facts.live)
    putJsonObject("card") {
        put("title", card.title)
        card.subtitle?.let { put("subtitle", it) }
    }
    if (facts.live) putJsonObject("channel") {
        facts.target.number?.let { put("number", it) }
        put("name", card.title)
        facts.target.programme?.let { put("programme", it.title) }
    }
    putJsonObject("profile") {
        put("id", facts.profileId)
        facts.profile?.name?.let { put("name", it) }
        sameOriginPath(facts.profile?.avatarUrl ?: facts.profile?.avatar, facts.origin)?.let { put("avatar_url", it) }
    }
    put("server", wireJson.encodeToJsonElement(ServerIdentity.serializer(), facts.server))
    put("sender_name", facts.senderName)
    facts.artwork?.let { put("artwork", it) }
    put("opening_line", "Opening stream…")
    putJsonObject("subtitle_appearance") {
        put("font_scale", facts.preferences.subtitle_font_scale)
        put("text_color", facts.preferences.subtitle_text_color)
        put("background_color", facts.preferences.subtitle_background_color)
        put("edge_style", facts.preferences.subtitleEdge)
        put("lift", facts.preferences.subtitle_lift ?: 0)
    }
    put("renew_after_seconds", facts.renewSeconds)
    if (facts.timelineOffsetMillis > 0) put("timeline_offset_seconds", facts.timelineOffsetMillis / 1000.0)
    if (!facts.live) putJsonObject("progress") {
        put("profile_id", facts.profileId)
        put("record", wireJson.encodeToJsonElement(PlaybackRecord.serializer(), PlaybackRecord(presentation = card, identity = card.identity,
            provider_id = card.provider_id, title = card.title, poster = card.poster, landscape = card.landscape,
            position_millis = 0, duration_millis = 0, updated_at_millis = 0, parent_identity = card.parent_identity,
            metadata_origin = card.metadata_origin)))
        card.parent_identity?.let { put("parent_identity", wireJson.encodeToJsonElement(MediaIdentity.serializer(), it)) }
    }
}

internal fun sameOriginPath(url: String?, origin: String): String? {
    val value = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (value.startsWith("/") && !value.startsWith("//")) return value
    val base = origin.trimEnd('/')
    return value.takeIf { it.startsWith("$base/") }?.removePrefix(base)
}
