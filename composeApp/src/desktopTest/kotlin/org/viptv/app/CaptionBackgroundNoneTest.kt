package org.viptv.app

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.features.settings.profilePreferences
import org.viptv.app.features.settings.tvSettings
import org.viptv.app.player.CAPTION_NO_BOX
import org.viptv.app.player.CaptionBacking
import org.viptv.app.player.boxedBackgrounds
import org.viptv.app.player.browserCaptionDeclarations
import org.viptv.app.player.captionBacking
import org.viptv.app.player.captionCssColour
import org.viptv.app.player.desktopSubtitleConfig
import org.viptv.app.player.mpv.mpvCaptionBackingOptions
import org.viptv.app.player.outlinedBackgrounds
import kotlin.test.*

class CaptionBackgroundNoneTest {
    private fun preferences(background: String) = ProfilePreferences(subtitle_background_color = background)

    @Test fun everyBackgroundIsEitherABoxOrAnOutline() {
        outlinedBackgrounds.forEach { assertEquals(CaptionBacking.Outline, captionBacking(it), "$it") }
        boxedBackgrounds.forEach { (value, argb) -> assertEquals(CaptionBacking.Box(argb), captionBacking(value), value) }
    }

    @Test fun mpvClearsItsBoxForNoneAndDrawsOneForBox() {
        assertEquals(listOf("sub-back-color" to "#00000000", "sub-border-style" to "outline-and-shadow"),
            mpvCaptionBackingOptions(captionBacking(CAPTION_NO_BOX)))
        assertEquals(listOf("sub-back-color" to "#B3000000", "sub-border-style" to "background-box"),
            mpvCaptionBackingOptions(captionBacking("#B3000000")))
    }

    @Test fun desktopAndWebOutlineEveryNoneAndBoxEveryBox() {
        outlinedBackgrounds.filterNotNull().forEach { value ->
            assertNull(desktopSubtitleConfig(preferences(value)).style?.backgroundColor, value)
            assertEquals("outline-and-shadow", mpvCaptionBackingOptions(captionBacking(value)).last().second, value)
            val css = browserCaptionDeclarations(preferences(value), 1f)
            assertContains(css, "background-color:transparent;", message = value)
            assertContains(css, "text-shadow:", message = value)
        }
        boxedBackgrounds.forEach { (value, argb) ->
            assertEquals(argb, desktopSubtitleConfig(preferences(value)).style?.backgroundColor, value)
            assertEquals("background-box", mpvCaptionBackingOptions(captionBacking(value)).last().second, value)
            assertEquals("background-color:${captionCssColour(argb)};", browserCaptionDeclarations(preferences(value), 1f), value)
        }
    }

    @Test fun aNoneSavedOnTheTvSettingsPageIsAnOutlineAfterARestart() {
        val boxed = preferences("#B3000000")
        val saved = boxed.tvSettings().copy(subtitleBackground = "None").profilePreferences(boxed)
        assertEquals(CAPTION_NO_BOX, saved.subtitle_background_color)
        assertEquals(CaptionBacking.Outline, captionBacking(saved.subtitle_background_color))
        assertEquals(boxed.subtitle_background_color, boxed.tvSettings().profilePreferences(boxed).subtitle_background_color)
    }
}
