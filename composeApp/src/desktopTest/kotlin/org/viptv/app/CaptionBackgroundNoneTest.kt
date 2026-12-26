package org.viptv.app

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.features.settings.SubtitleStyleSetting
import org.viptv.app.features.settings.profilePreferences
import org.viptv.app.features.settings.tvSettings
import org.viptv.app.player.CAPTION_NO_BOX
import org.viptv.app.player.CaptionEdge
import org.viptv.app.player.boxedBackgrounds
import org.viptv.app.player.browserCaptionDeclarations
import org.viptv.app.player.captionBox
import org.viptv.app.player.captionCssColour
import org.viptv.app.player.captionLook
import org.viptv.app.player.mpv.mpvCaptionOptions
import org.viptv.app.player.outlinedBackgrounds
import kotlin.test.*

class CaptionBackgroundNoneTest {
    private fun look(background: String) = captionLook(ProfilePreferences(subtitle_background_color = background))

    @Test fun everyBackgroundIsEitherABoxOrAnOutline() {
        outlinedBackgrounds.forEach { assertNull(captionBox(it), "$it") }
        boxedBackgrounds.forEach { (value, argb) -> assertEquals(argb, captionBox(value), value) }
    }

    @Test fun mpvClearsItsBoxForNoneAndDrawsOneForBox() {
        fun box(background: String) = mpvCaptionOptions(look(background)).let { it["sub-back-color"] to it["sub-border-style"] }
        assertEquals("#00000000" to "outline-and-shadow", box(CAPTION_NO_BOX))
        assertEquals("#B3000000" to "background-box", box("#B3000000"))
    }

    @Test fun desktopAndWebOutlineEveryNoneAndBoxEveryBox() {
        outlinedBackgrounds.filterNotNull().forEach { value ->
            val look = look(value)
            assertEquals(null to CaptionEdge.Outline, look.box to look.edge, value)
            assertEquals("outline-and-shadow", mpvCaptionOptions(look)["sub-border-style"], value)
            val css = browserCaptionDeclarations(look)
            assertContains(css, "background-color:transparent;", message = value)
            assertContains(css, "text-shadow:", message = value)
        }
        boxedBackgrounds.forEach { (value, argb) ->
            val look = look(value)
            assertEquals(argb to CaptionEdge.None, look.box to look.edge, value)
            assertEquals("background-box", mpvCaptionOptions(look)["sub-border-style"], value)
            assertEquals("background-color:${captionCssColour(argb)};", browserCaptionDeclarations(look), value)
        }
    }

    @Test fun aNoneSavedOnTheTvSettingsPageIsAnOutlineAfterARestart() {
        val boxed = ProfilePreferences(subtitle_background_color = "#B3000000")
        val page = boxed.tvSettings()
        val saved = page.copy(subtitleStyle = SubtitleStyleSetting.Background.choose(page.subtitleStyle, "None")).profilePreferences(boxed)
        assertEquals(CAPTION_NO_BOX, saved.subtitle_background_color)
        assertEquals(CaptionEdge.Outline, captionLook(saved).edge)
        assertEquals(boxed.subtitle_background_color, page.profilePreferences(boxed).subtitle_background_color)
    }
}
