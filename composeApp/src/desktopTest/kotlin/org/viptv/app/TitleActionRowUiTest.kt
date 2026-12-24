@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule
import org.viptv.app.components.TextButton
import org.viptv.app.components.TitleActionRow
import org.viptv.app.connection.AccountDevice
import org.viptv.app.features.settings.AccountDeviceRow
import org.viptv.app.features.settings.AddonSettingsRow
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.IntegrationConnection

@TestTimeout(120)
class TitleActionRowUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val longName = "MDblist Stremio Catalog and Watch Activity Add-on"
    private val addon = IntegrationConnection("addon:1", "stremio", "1", null, longName, true, 1, listOf(Capability.METADATA, Capability.SOURCES))
    private val device = AccountDevice("device-1", "A very long living room television name", "tv", 1L, current = false, can_sign_out = true, can_rename = true)
    private val scales = listOf(1f, 1.3f, 2f)

    @Test fun titleAndActionsWrapAndKeepEveryWordWhole() {
        val failures = mutableMapOf<String, List<String>>()
        for (width in listOf(280, 340, 460, 620)) for (scale in scales) {
            val scene = scene(width, scale, fillHeight = 600) {
                TitleActionRow(
                    title = { Text(longName, fontSize = 15.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    actions = {
                        TextButton(onClick = {}) { Text("Reconfigure", fontSize = 14.sp) }
                        TextButton(onClick = {}) { Text("Remove", fontSize = 14.sp) }
                    },
                )
            }
            val found = check(scene, width)
            if (found.isNotEmpty()) failures["$width @${scale}x"] = found
            scene.close()
        }
        assertTrue(failures.isEmpty(), failures.entries.joinToString("\n") { "${it.key}: ${it.value.joinToString("; ")}" })
    }

    @Test fun addonRowKeepsEveryWordAndButtonWhole() {
        val failures = mutableMapOf<String, List<String>>()
        for (compact in listOf(false, true)) for (width in listOf(300, 340, 400, 520)) for (scale in scales) {
            val scene = scene(width, scale, fillHeight = 900) {
                AddonSettingsRow(
                    addon = addon,
                    enabled = true,
                    busy = false,
                    manageable = true,
                    toggle = {},
                    remove = {},
                    configurable = true,
                    reconfigure = {},
                    compact = compact,
                )
            }
            val found = check(scene, width)
            if (found.isNotEmpty()) failures["compact=$compact $width @${scale}x"] = found
            scene.close()
        }
        assertTrue(failures.isEmpty(), failures.entries.joinToString("\n") { "${it.key}: ${it.value.joinToString("; ")}" })
    }

    @Test fun deviceRowKeepsEveryWordAndButtonWhole() {
        val failures = mutableMapOf<String, List<String>>()
        for (width in listOf(300, 360, 520)) for (scale in scales) {
            val scene = scene(width, scale, fillHeight = 600) {
                AccountDeviceRow(
                    device = device,
                    now = 2_000_000L,
                    clock24 = true,
                    compact = false,
                    focus = FocusRequester(),
                    rename = {},
                    signOut = {},
                    more = {},
                )
            }
            val found = check(scene, width)
            if (found.isNotEmpty()) failures["$width @${scale}x"] = found
            scene.close()
        }
        assertTrue(failures.isEmpty(), failures.entries.joinToString("\n") { "${it.key}: ${it.value.joinToString("; ")}" })
    }

    // At normal text size the actions stay beside the title; only when a word no longer fits do they move under it.
    @Test fun actionsStayBesideAtNormalTextAndMoveUnderAtLargeText() {
        val wide = scene(620, 1f, fillHeight = 260) {
            TitleActionRow(
                title = { Text("Providers", fontSize = 15.sp) },
                modifier = Modifier.fillMaxWidth(),
                actions = { TextButton(onClick = {}) { Text("Use recommended", fontSize = 14.sp) } },
            )
        }
        try {
            settle(wide)
            val title = textNode(wide, "Providers")!!
            val action = textNode(wide, "Use recommended")!!
            assertTrue(action.boundsInRoot.center.y in title.boundsInRoot.top..title.boundsInRoot.bottom, "the action sits beside the title at 1.0")
        } finally { wide.close() }
        val narrow = scene(280, 2f, fillHeight = 260) {
            TitleActionRow(
                title = { Text(longName, fontSize = 15.sp) },
                modifier = Modifier.fillMaxWidth(),
                actions = { TextButton(onClick = {}) { Text("Reconfigure", fontSize = 14.sp) } },
            )
        }
        try {
            settle(narrow)
            val title = textNode(narrow, longName)!!
            val action = textNode(narrow, "Reconfigure")!!
            assertTrue(action.boundsInRoot.top >= title.boundsInRoot.bottom - 1f, "the action moves under the title at 2.0")
        } finally { narrow.close() }
    }

    private fun scene(width: Int, scale: Float, fillHeight: Int, content: @Composable () -> Unit): ImageComposeScene {
        val scene = ImageComposeScene(width, fillHeight, Density(1f, scale), coroutineContext = UiSceneDispatcher) {
            ViptvTheme(false) {
                Box(Modifier.width(width.dp).padding(12.dp)) {
                    androidx.compose.material3.Surface(color = Palette.surface) { Column { content() } }
                }
            }
        }
        settle(scene)
        return scene
    }

    private fun settle(scene: ImageComposeScene) {
        var previous = ""
        scene.renderUntil(timeout = 10.seconds, what = "the row to settle") {
            val signature = texts(scene).joinToString("|") { "${it.label()}@${it.boundsInRoot}" }
            val settled = signature.isNotEmpty() && signature == previous
            previous = signature
            settled
        }
    }

    private fun check(scene: ImageComposeScene, width: Int): List<String> {
        val nodes = scene.semanticsNodes()
        val found = mutableListOf<String>()
        for (node in nodes.filter { it.config.contains(SemanticsActions.GetTextLayoutResult) }) {
            val layout = node.layout() ?: continue
            val label = node.label()
            if (label.isBlank()) continue
            val paragraph = layout.multiParagraph
            if (paragraph.height > layout.size.height + 1f) found += "'$label' needs ${paragraph.height.toInt()}px and gets ${layout.size.height.toInt()}px"
            if (layout.overflowsWidth()) found += "'$label' overflows its width"
            val content = layout.layoutInput.text.text
            (1 until layout.lineCount).firstOrNull { line ->
                val split = layout.getLineEnd(line - 1)
                split in 1 until content.length && content[split - 1].isLetterOrDigit() && content[split].isLetterOrDigit()
            }?.let { line -> found += "'$label' breaks mid-word at line $line" }
            val bounds = node.boundsInRoot
            if (bounds.left < -0.5f || bounds.right > width + 0.5f) found += "'$label' is outside the row at $bounds"
        }
        for (node in nodes.filter { it.config.contains(SemanticsActions.OnClick) }) {
            val bounds = node.boundsInRoot
            if (bounds.left < -0.5f || bounds.right > width + 0.5f) found += "a button is outside the row at $bounds"
        }
        return found
    }

    private fun texts(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsNodes().filter { it.config.contains(SemanticsActions.GetTextLayoutResult) }

    private fun textNode(scene: ImageComposeScene, expected: String): SemanticsNode? =
        texts(scene).firstOrNull { it.label() == expected }

    private fun SemanticsNode.label(): String =
        config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private fun SemanticsNode.layout(): TextLayoutResult? {
        val results = mutableListOf<TextLayoutResult>()
        config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        return results.singleOrNull()
    }
}
