package org.viptv.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.ChevronRight
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Monitor
import org.junit.Rule
import org.viptv.app.connection.Profile
import org.viptv.app.features.settings.ProfilePageActions
import org.viptv.app.features.settings.ProfilePageValues
import org.viptv.app.features.settings.ProfileSettingsPage
import org.viptv.app.features.settings.SettingsItem
import org.viptv.app.features.settings.SettingsLayout
import org.viptv.app.features.settings.SettingsValueRow
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class SettingsValueRowTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private var frame = 0L
    private val rating = "Movies up to PG-13 · Series up to TV-14"

    private val values = ProfilePageValues(profile = Profile("2", "Child", null), local = false, kids = true, maxAge = 10,
        approvedTitles = 12, householdUnlocked = true, audioLanguage = "Português (Brasil)",
        subtitleLanguage = "Português (Brasil)", policy = parentKids(true, 10, "PG-13", "TV-14"))

    private fun scene(width: Int, height: Int, content: @androidx.compose.runtime.Composable () -> Unit) =
        uiScene(width, height, Density(1f)) {
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) { content() } }
        }

    private fun render(scene: ImageComposeScene) = repeat(12) { scene.renderFrame(++frame * 16_666_667L) }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

    private fun mergedNodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }

    private fun textOf(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private fun node(scene: ImageComposeScene, expected: String): SemanticsNode =
        nodes(scene).firstOrNull { textOf(it) == expected } ?: fail("no node for '$expected'")

    private fun rowNode(scene: ImageComposeScene, expected: String): SemanticsNode =
        mergedNodes(scene).firstOrNull {
            val texts = it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text }
            texts.firstOrNull() == expected || texts.singleOrNull() == expected
        } ?: fail("no row for '$expected'")

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    @Test fun aShortValueEndsAtTheRowEndBesideTheChevron() {
        val scene = scene(390, 400) {
            Surface(Modifier.fillMaxWidth(), color = Palette.background) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    SettingsValueRow("Approved titles", "12", Modifier.weight(1f))
                    Icon(Lucide.ChevronRight, null, Modifier.size(17.dp))
                }
            }
        }
        try {
            render(scene)
            val short = node(scene, "12").boundsInRoot
            assertEquals(344f, short.right, 1f, "a short value ends beside the chevron")
            assertTrue(short.left > 200f, "the label keeps its share, the value starts at ${short.left}")
        } finally { scene.close() }
    }

    @Test fun theLabelIsReadableOnAPhone() {
        val scene = scene(390, 400) {
            Surface(Modifier.fillMaxWidth(), color = Palette.background) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    SettingsValueRow("Maturity limit", rating, Modifier.weight(1f))
                    Icon(Lucide.ChevronRight, null, Modifier.size(17.dp))
                }
            }
        }
        try {
            render(scene)
            val label = node(scene, "Maturity limit")
            val result = layout(label)
            val content = result.layoutInput.text.text
            assertTrue(!result.overflowsWidth(), "the label stays inside its width")
            assertTrue(result.lineCount > 0, "the label draws")
            (1 until result.lineCount).firstOrNull { line ->
                val split = result.getLineEnd(line - 1)
                split in 1 until content.length && content[split - 1].isLetterOrDigit() && content[split].isLetterOrDigit()
            }?.let { fail("the label breaks inside a word at line $it") }
        } finally { scene.close() }
    }

    @Test fun aWideRowShowsTheWholeValue() {
        val scene = scene(1280, 400) {
            Surface(Modifier.fillMaxWidth(), color = Palette.background) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    SettingsValueRow("Maturity limit", rating, Modifier.weight(1f))
                    Icon(Lucide.ChevronRight, null, Modifier.size(17.dp))
                }
            }
        }
        try {
            render(scene)
            val result = layout(node(scene, rating))
            assertEquals(1, result.lineCount, "a wide row shows the whole value on one line")
            assertTrue(!result.overflowsWidth(), "the value stays inside its width")
            assertTrue(result.size.height >= result.multiParagraph.height - 1f, "the value is not clipped")
        } finally { scene.close() }
    }

    @Test fun everyProfileRowKeepsItsLabelOnAPhone() {
        val scene = scene(390, 900) {
            ProfileSettingsPage(values, false, null, 0L, null, ProfilePageActions(), SettingsLayout.Phone)
        }
        try {
            render(scene)
            for (row in listOf("Maturity limit", "Language", "Approved titles")) {
                val height = rowNode(scene, row).boundsInRoot.height
                assertTrue(height < 120f, "$row keeps a settings-row height, was $height tall")
                assertTrue(height > 40f, "$row still draws its label and note, was $height tall")
            }
        } finally { scene.close() }
    }

    @Test fun theShellRowUsesTheSameShapeOnAPhone() {
        val scene = scene(390, 400) {
            Column(Modifier.fillMaxSize()) {
                Surface(Modifier.fillMaxWidth(), color = Palette.background) {
                    SettingsItem("Watch on TV", Lucide.Monitor, subtitle = "Use this phone as a Vizio TV remote",
                        value = "Living room television, second floor") {}
                }
            }
        }
        try {
            render(scene)
            val height = rowNode(scene, "Watch on TV").boundsInRoot.height
            assertTrue(height < 120f, "the shell row keeps a settings-row height, was $height tall")
            assertTrue(height > 40f, "the shell row still draws its label and note, was $height tall")
        } finally { scene.close() }
    }
}
