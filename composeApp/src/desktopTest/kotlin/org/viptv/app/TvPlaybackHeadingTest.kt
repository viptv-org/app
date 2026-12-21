package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.viptv.app.connection.Profile
import org.viptv.app.features.settings.SettingsScreen
import org.viptv.app.features.settings.TvSettingsPreferences
import org.viptv.app.features.settings.profileScopeHeading
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class TvPlaybackHeadingTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun theHeadingNamesTheProfileOnlyWhenItHasAName() {
        assertEquals("These apply to this profile.", profileScopeHeading(null))
        assertEquals("These apply to this profile.", profileScopeHeading("  "))
        assertEquals("These apply to vynxc’s profile.", profileScopeHeading("vynxc"))
    }

    @Test fun theTvPlaybackHeadingRendersBothCases() {
        for ((name, expected) in listOf(null to "These apply to this profile.", "vynxc" to "These apply to vynxc’s profile.")) {
            val surface = Surfaces.tv
            val scene = surface.scene(deterministicImages) { surface.Themed {
                SettingsScreen(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, {},
                    profile = name?.let { Profile("p1", it, null) }, television = true, initialSection = "Playback",
                    tvPreferences = TvSettingsPreferences(), changeTvPreferences = { _, _ -> })
            } }
            try {
                scene.renderUntil(what = "the TV Playback heading") {
                    scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }.any { text(it) == expected }
                }
                val subtitles = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }.map(::text)
                assertTrue(subtitles.contains(expected), "$name: saw $subtitles")
                assertFalse(subtitles.any { it.contains("profile’s profile") }, "$name: saw $subtitles")
            } finally { scene.close() }
        }
    }

    private fun text(node: SemanticsNode): String = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
}
