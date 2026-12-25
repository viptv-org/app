package org.viptv.app.connection

import io.ktor.http.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class ProfilePreferences(
    val preferred_audio_language: String? = null,
    val preferred_subtitle_language: String? = null,
    val subtitles_enabled: Boolean = true,
    val source_selection: String = "ask",
    val max_quality_height: Int? = null,
    val subtitle_font_scale: Double = 1.0,
    val subtitle_text_color: String = "#FFFFFF",
    val subtitle_background_color: String = "#00000000",
    val subtitle_edge_style: String? = null,
    val subtitle_lift: Int? = null,
    val hdr_preference: String = "any",
    val subtitle_mode: String? = null,
    val next_episode_button: Boolean = true,
    val skip_intros: Boolean = true,
    val skip_credits: Boolean? = null,
    val remembered_source_reuse: Boolean = true,
    val match_frame_rate: Boolean = true,
)

val ProfilePreferences.skipCredits: Boolean get() = skip_credits ?: true

val ProfilePreferences.subtitleEdge: String get() = subtitle_edge_style ?: "auto"

/** Only a server that sent both keys can store them. */
val ProfilePreferences.storesSubtitleEdgeAndLift: Boolean get() = subtitle_edge_style != null && subtitle_lift != null

private val subtitleModes = setOf("always", "foreign", "never")

val ProfilePreferences.subtitleMode: String
    get() = subtitle_mode?.takeIf { it in subtitleModes } ?: if (subtitles_enabled) "always" else "never"

fun ProfilePreferences.withSubtitleMode(mode: String): ProfilePreferences =
    copy(subtitle_mode = mode.takeIf { it in subtitleModes } ?: "always").let { it.copy(subtitles_enabled = it.subtitle_mode != "never") }

@Serializable
data class PreferencesSnapshot(val revision: Long = 0, val preferences: ProfilePreferences = ProfilePreferences())

private val preferencesCodec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

// Servers reject fields they predate, so defaults stay out; skip_credits, subtitle_edge_style and subtitle_lift go only to servers that sent them.
internal fun profilePreferencesWire(preferences: ProfilePreferences): JsonObject {
    val mode = preferences.subtitleMode
    val encoded = preferencesCodec.encodeToJsonElement(preferences.copy(subtitles_enabled = mode != "never")).jsonObject.toMutableMap()
    if (preferences.hdr_preference == "any") encoded -= "hdr_preference"
    if (preferences.next_episode_button) encoded -= "next_episode_button"
    if (preferences.skip_credits == null) encoded -= "skip_credits"
    if (preferences.subtitle_edge_style == null) encoded -= "subtitle_edge_style"
    if (preferences.subtitle_lift == null) encoded -= "subtitle_lift"
    if (preferences.remembered_source_reuse) encoded -= "remembered_source_reuse"
    if (mode == "foreign") encoded["subtitle_mode"] = JsonPrimitive(mode) else encoded -= "subtitle_mode"
    return JsonObject(encoded)
}

suspend fun RemoteConnection.profilePreferences(profile: String): PreferencesSnapshot =
    preferencesCodec.decodeFromJsonElement(call("/api/profiles/${profile.encodeURLPathPart()}/preferences"))

suspend fun RemoteConnection.updateProfilePreferences(profile: String, revision: Long, preferences: ProfilePreferences): PreferencesSnapshot =
    preferencesCodec.decodeFromJsonElement(call("/api/profiles/${profile.encodeURLPathPart()}/preferences", HttpMethod.Put,
        buildJsonObject { put("revision", revision); put("preferences", profilePreferencesWire(preferences)) }))
