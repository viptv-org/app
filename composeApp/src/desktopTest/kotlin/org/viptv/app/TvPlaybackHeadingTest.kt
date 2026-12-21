package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.Profile
import org.viptv.app.features.settings.SettingsScreen
import org.viptv.app.features.settings.TvSettingsPreferences
import org.viptv.app.features.settings.profileScopeHeading
import org.viptv.app.theme.ViptvTheme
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

    @Test fun theTvPlaybackHeadingRendersBothCases() = runBlocking {
        for ((name, expected) in listOf(null to "These apply to this profile.", "vynxc" to "These apply to vynxc’s profile.")) {
            val scene = ImageComposeScene(1920, 1080, Density(1f)) { ViptvTheme(true) {
                SettingsScreen(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, {},
                    profile = name?.let { Profile("p1", it, null) }, television = true, initialSection = "Playback",
                    tvPreferences = TvSettingsPreferences(), changeTvPreferences = { _, _ -> })
            } }
            try {
                repeat(20) { scene.render(it * 16_666_667L).close(); delay(4) }
                val subtitles = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }.map(::text)
                assertTrue(subtitles.contains(expected), "$name: saw $subtitles")
                assertFalse(subtitles.any { it.contains("profile’s profile") }, "$name: saw $subtitles")
            } finally { scene.close() }
        }
    }

    private fun text(node: SemanticsNode): String = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
}
