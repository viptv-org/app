package org.viptv.app

import androidx.compose.material3.Text
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.*
import org.viptv.app.features.settings.SettingsScreen
import org.viptv.app.theme.ViptvTheme
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class PhoneSettingsRoutingTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    @Test fun phoneOpensAvailablePreferencesAndReturnsToSettings() {
        val scene = uiScene(390, 844) {
            ViptvTheme { SettingsScreen(false,emptyList(),emptySet(),false,null,null,{}, { _, _ -> },{}, {},{},
                preferences = { Text("Preferences from the selected profile") }) }
        }
        var frame = 0L
        fun render() = repeat(12) { scene.renderFrame(frame++ * 16_666_667L) }
        fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node)+node.children.flatMap(::flatten)
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        fun matches(node: SemanticsNode, value: String) = node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == value } == true ||
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(value) == true
        fun click(value: String) {
            frame = scene.clickWhenReady(what = "a clickable '$value'", from = frame) {
                nodes().firstOrNull { matches(it, value) && it.config.contains(SemanticsActions.OnClick) }
            }
            render()
        }
        try {
            render()
            for (label in listOf("Playback","Subtitles & audio")) {
                click(label)
                assertTrue(nodes().any { matches(it,"Preferences from the selected profile") })
                click("Back")
                assertTrue(nodes().any { matches(it,"Settings") })
            }
        } finally { scene.close() }
    }
}
