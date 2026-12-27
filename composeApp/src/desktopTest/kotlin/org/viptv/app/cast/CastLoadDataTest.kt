package org.viptv.app.cast

import kotlinx.serialization.json.*
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.ServerIdentity
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

class CastLoadDataTest {
    private val origin = "https://viptv.test"
    private val profile = Profile("p1", "Emma", null, avatarUrl = "https://viptv.test/api/profiles/p1/avatar")
    private val artwork = buildJsonObject { put("logo", "/api/cast/artwork/x/logo?exp=1&sig=a") }

    private fun facts(target: CastTarget, live: Boolean, server: ServerIdentity = ServerIdentity("viptv.test", "home"),
        preferences: ProfilePreferences = ProfilePreferences(subtitle_font_scale = 1.25, subtitle_text_color = "#FFFF00", subtitle_background_color = "#000000CC"),
        timelineOffsetMillis: Long = 0) = CastLoadFacts("play-1", "tok", live, target, profile, origin, "Pixel 9", artwork, preferences, 20, "p1", server, timelineOffsetMillis)

    @Test
    fun liveLoadCarriesTheChannelAndNoProgress() {
        val card = Card(MediaIdentity("ch", "channel", emptyList()), provider_id = "iptv", title = "BBC One", badges = emptyList())
        val data = castCustomData(facts(CastTarget(card, channelId = "ch", number = "101", programme = CastProgramme("News", "6:00–7:00", 0.5f)), live = true))
        assertEquals("play-1", data["playback_id"]?.jsonPrimitive?.content)
        assertEquals("tok", data["cast_token"]?.jsonPrimitive?.content)
        assertEquals(true, data["live"]?.jsonPrimitive?.boolean)
        assertEquals(buildJsonObject { put("number", "101"); put("name", "BBC One"); put("programme", "News") }, data["channel"])
        assertEquals(buildJsonObject { put("id", "p1"); put("name", "Emma"); put("avatar_url", "/api/profiles/p1/avatar") }, data["profile"])
        assertEquals("Pixel 9", data["sender_name"]?.jsonPrimitive?.content)
        assertEquals(artwork, data["artwork"])
        assertEquals(1.25, data["subtitle_appearance"]?.jsonObject?.get("font_scale")?.jsonPrimitive?.double)
        assertEquals("auto" to 0, data["subtitle_appearance"]?.jsonObject?.let { it["edge_style"]?.jsonPrimitive?.content to it["lift"]?.jsonPrimitive?.int })
        assertEquals(20, data["renew_after_seconds"]?.jsonPrimitive?.int)
        assertNull(data["progress"])
    }

    @Test
    fun theLoadCarriesAStoredEdgeStyleAndLift() {
        val card = Card(MediaIdentity("film", "movie", emptyList()), provider_id = "meta", title = "Harbour Lights", badges = emptyList())
        val style = castCustomData(facts(CastTarget(card), live = false, preferences = ProfilePreferences(subtitle_edge_style = "shadow",
            subtitle_lift = 10)))["subtitle_appearance"]?.jsonObject
        assertEquals("shadow" to 10, style?.get("edge_style")?.jsonPrimitive?.content to style?.get("lift")?.jsonPrimitive?.int)
    }

    @Test
    fun vodLoadCarriesTheProgressRecordForTheReceiver() {
        val show = MediaIdentity("show", "series", emptyList())
        val card = Card(MediaIdentity("ep", "episode", emptyList()), provider_id = "meta", title = "Pilot", subtitle = "S1 · E1", badges = emptyList(), parent_identity = show)
        val data = castCustomData(facts(CastTarget(card), live = false))
        assertNull(data["channel"])
        assertEquals(buildJsonObject { put("title", "Pilot"); put("subtitle", "S1 · E1") }, data["card"])
        val progress = assertNotNull(data["progress"]?.jsonObject)
        assertEquals("p1", progress["profile_id"]?.jsonPrimitive?.content)
        assertEquals("ep", progress["record"]?.jsonObject?.get("identity")?.jsonObject?.get("id")?.jsonPrimitive?.content)
        assertEquals("show", progress["parent_identity"]?.jsonObject?.get("id")?.jsonPrimitive?.content)
    }

    @Test
    fun theLoadTellsTheReceiverWhereItsMediaBegins() {
        val film = CastTarget(Card(MediaIdentity("film", "movie", emptyList()), provider_id = "meta", title = "Harbour Lights", badges = emptyList()))
        assertEquals(2_400.5, castCustomData(facts(film, live = false, timelineOffsetMillis = 2_400_500))["timeline_offset_seconds"]?.jsonPrimitive?.double)
        assertNull(castCustomData(facts(film, live = false))["timeline_offset_seconds"])
    }

    @Test
    fun theLoadNamesItsServer() {
        val card = Card(MediaIdentity("film", "movie", emptyList()), provider_id = "meta", title = "Harbour Lights", badges = emptyList())
        assertEquals(buildJsonObject { put("address", "viptv.test"); put("id", "home") }, castCustomData(facts(CastTarget(card), live = false))["server"])
        assertEquals(buildJsonObject { put("address", "viptv.test") },
            castCustomData(facts(CastTarget(card), live = false, server = ServerIdentity("viptv.test")))["server"])
    }

    @Test
    fun avatarsOutsideTheOriginAreNeverSent() {
        assertEquals("/a.png", sameOriginPath("/a.png", origin))
        assertEquals("/api/x", sameOriginPath("https://viptv.test/api/x", origin))
        assertNull(sameOriginPath("https://cdn.example/a.png", origin))
        assertNull(sameOriginPath("//cdn.example/a.png", origin))
    }
}
