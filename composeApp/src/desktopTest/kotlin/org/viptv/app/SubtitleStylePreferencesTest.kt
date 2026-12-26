package org.viptv.app

import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.settings.*
import org.viptv.app.player.captionLook
import kotlin.test.*

class SubtitleStylePreferencesTest {
    @Test fun serializedPreferencesPreserveEverySupportedRustField() {
        val json = Json { encodeDefaults = true }
        val original = ProfilePreferences("pt-BR", "ja", false, "best", 1080, 1.3, "#FFE16B", "#CC102030",
            subtitle_edge_style = "shadow", subtitle_lift = 10)
        val encoded = json.encodeToJsonElement(original).jsonObject
        assertEquals(setOf("preferred_audio_language", "preferred_subtitle_language", "subtitles_enabled", "source_selection", "max_quality_height",
            "subtitle_font_scale", "subtitle_text_color", "subtitle_background_color", "subtitle_edge_style", "subtitle_lift", "hdr_preference", "subtitle_mode",
            "next_episode_button", "skip_intros", "skip_credits", "remembered_source_reuse", "match_frame_rate"), encoded.keys)
        assertEquals(original, json.decodeFromJsonElement<ProfilePreferences>(encoded))
        assertEquals(original, original.tvSettings().profilePreferences(original))
    }
    @Test fun savingSubtitleSizeLeavesMatchFrameRateAsStored() {
        val json = Json { ignoreUnknownKeys = true }
        val snapshot = json.decodeFromString<PreferencesSnapshot>(
            """{"revision":4,"preferences":{"match_frame_rate":false,"subtitle_font_scale":1.0}}""")
        assertFalse(snapshot.preferences.match_frame_rate)
        val larger = snapshot.preferences.copy(subtitle_font_scale = 1.25)
        val wire = profilePreferencesWire(larger)
        assertFalse(wire.getValue("match_frame_rate").jsonPrimitive.boolean)
        assertEquals(1.25, wire.getValue("subtitle_font_scale").jsonPrimitive.double)
        val stored = json.decodeFromString<ProfilePreferences>(wire.toString())
        assertFalse(stored.match_frame_rate)
        assertEquals(1.25, stored.subtitle_font_scale)
    }
    @Test fun changingTvLanguageRetainsCustomStylesAndChangingBackgroundWritesSupportedColor() {
        val original = ProfilePreferences(subtitle_font_scale = .5, subtitle_text_color = "#123456", subtitle_background_color = "#60102030")
        val changed = original.tvSettings().copy(audioLanguage = "French").profilePreferences(original)
        assertEquals(original.copy(preferred_audio_language = "fr"), changed)
        fun background(from: ProfilePreferences, step: String) = from.tvSettings().let { page ->
            page.copy(subtitleStyle = SubtitleStyleSetting.Background.choose(page.subtitleStyle, step)).profilePreferences(from) }
        assertEquals(original.copy(subtitle_background_color = "#00000000"), background(original, "None"))
        assertEquals(original.copy(subtitle_background_color = "#BF102030"), background(original, "75%"), "A step changes the opacity, not the colour")
        assertEquals("#BF000000", background(ProfilePreferences(), "75%").subtitle_background_color)
    }

    private val old = Json { ignoreUnknownKeys = true }.decodeFromString<ProfilePreferences>(
        """{"subtitle_font_scale":1.0,"subtitle_text_color":"#FFFFFF","subtitle_background_color":"#B3000000"}""")

    @Test fun aSeventyPercentBoxStaysSoUntilAStepIsPressed() {
        assertEquals(0xB3000000.toInt(), captionLook(old).box)
        assertEquals("75%", SubtitleStyleSetting.Background.selected(old), "The nearest step is marked")
        assertEquals("Box", SubtitleStyleSetting.Background.panelSelected(old))
        val others = SubtitleStyleSetting.entries.filter { it != SubtitleStyleSetting.Background }.fold(old) { value, setting ->
            setting.choose(value, setting.choices.last()) }
        assertEquals("#B3000000", others.subtitle_background_color)
        assertEquals("#B3000000", others.tvSettings().copy(audioLanguage = "French").profilePreferences(others).subtitle_background_color)
        assertEquals("#B3000000", profilePreferencesWire(others).getValue("subtitle_background_color").jsonPrimitive.content)
        assertEquals("#BF000000", SubtitleStyleSetting.Background.choose(old, "75%").subtitle_background_color)
    }

    @Test fun thePanelsBoxBringsBackTheOneItShowed() {
        val none = SubtitleStyleSetting.Background.choosePanel(old, "None", shownBox = "#B3000000")
        assertEquals("#00000000", none.subtitle_background_color)
        assertEquals("None", SubtitleStyleSetting.Background.panelSelected(none))
        assertEquals(old, SubtitleStyleSetting.Background.choosePanel(none, "Box", shownBox = "#B3000000"))
    }

    @Test fun edgeStyleAndPositionShowWhatIsDrawnAndExistOnlyWhereTheServerStoresThem() {
        assertEquals(listOf("Size", "Background", "Text colour"), subtitleStyleSettings(old).map { it.row })
        val stored = old.copy(subtitle_edge_style = "auto", subtitle_lift = 0)
        assertEquals(SubtitleStyleSetting.entries, subtitleStyleSettings(stored))
        assertEquals("None", SubtitleStyleSetting.EdgeStyle.selected(stored), "Nothing is drawn round text in a box")
        val bare = stored.copy(subtitle_background_color = "#00000000")
        assertEquals("Outline", SubtitleStyleSetting.EdgeStyle.selected(bare))
        SubtitleStyleSetting.EdgeStyle.choices.forEach { choice ->
            val chosen = SubtitleStyleSetting.EdgeStyle.choose(bare, choice)
            assertEquals(choice.lowercase(), chosen.subtitle_edge_style)
            assertEquals(choice, SubtitleStyleSetting.EdgeStyle.selected(chosen))
        }
        assertEquals(listOf(0, 10, 20), SubtitleStyleSetting.Position.choices.map { SubtitleStyleSetting.Position.choose(bare, it).subtitle_lift })
        assertEquals(listOf("Bottom", "Raised", "Raised", "High", "High"),
            listOf(3, 8, 14, 17, 40).map { SubtitleStyleSetting.Position.selected(bare.copy(subtitle_lift = it)) })
    }

    @Test fun anUnlistedColourSelectsNothingAndReadsCustom() {
        val teal = old.copy(subtitle_text_color = "#123456")
        assertNull(SubtitleStyleSetting.TextColour.selected(teal))
        assertEquals("Custom", SubtitleStyleSetting.TextColour.label(teal))
        assertEquals("Yellow", SubtitleStyleSetting.TextColour.label(old.copy(subtitle_text_color = "#ffffe16b")))
    }
}
