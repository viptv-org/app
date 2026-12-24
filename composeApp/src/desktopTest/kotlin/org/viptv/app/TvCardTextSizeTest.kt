@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Rule
import org.viptv.app.features.settings.DeviceRecordStore
import org.viptv.app.features.settings.TvDisplayPreferences
import org.viptv.app.features.settings.TvDisplayState
import org.viptv.app.features.settings.decodeTvDisplay
import org.viptv.app.features.settings.tvTextScale
import org.viptv.app.guardrails.TestTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private enum class CardSurface(val file: String, val what: String, val tag: String, val metric: String, val buttons: List<String>) {
    UpdateCard("update-card", "the update card", "app-update-prompt", "Update available", listOf("Update", "Later")),
    UpdateRequired("update-required", "the update-required notice", "app-update-prompt", "Update required", listOf("Update", "Not now")),
    CrashCard("crash-card", "the crash card", "crash-report-prompt", "Send report", listOf("Send report", "No")),
    BothCards("both-cards", "both cards", "app-update-prompt", "Update available", listOf("Update", "Later")),
    Updating("updating", "the Updating screen", "app-updating", "Updating VIPTV to 0.1.1301…", emptyList()),
    Allowing("allowing-updates", "the Updating screen's permission step", "app-updating", "Allow updates", listOf("Open settings", "Later")),
}

private enum class SettingSize(val label: String, val scale: Float) {
    Default("Default", 1f), Large("Large", 1.15f), Larger("Larger", 1.3f)
}

@TestTimeout(600)
class TvCardTextSizeTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Store(var raw: String? = null) : DeviceRecordStore {
        override fun read() = raw
        override fun write(value: String) { raw = value }
    }

    private fun scene(display: TvDisplayState = TvDisplayState(TvDisplayPreferences(), Store())) =
        TvCornerScene(deterministicImages, 1f, display = display)

    private fun TvCornerScene.show(surface: CardSurface) {
        open()
        when (surface) {
            CardSurface.UpdateCard -> {
                focus("Movies")
                update()
                until("the update card to take focus") { focusedLabel().contains("Update") }
            }
            CardSurface.UpdateRequired -> {
                focus("Movies")
                requiredUpdate(true)
                until("the update-required notice") { nodes.any { nodeText(it) == "Update required" } }
                until("its buttons") { focusedLabel().contains("Update") }
            }
            CardSurface.CrashCard -> {
                focus("Movies")
                crash(true)
                until("the crash card") { bounds("crash-report-prompt") != null }
            }
            CardSurface.BothCards -> {
                focus("Movies")
                crash(true)
                until("the crash card") { bounds("crash-report-prompt") != null }
                update()
                until("the update card to take focus") { focusedLabel().contains("Update") }
                until("both cards") { bounds("app-update-prompt") != null && bounds("crash-report-prompt") != null }
            }
            CardSurface.Updating -> updating()
            CardSurface.Allowing -> {
                updating(allowedInstall = false)
                until("the permission step") { nodes.any { nodeText(it) == "Allow updates" } }
            }
        }
    }

    private fun nodeText(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }

    private fun SemanticsNode.layout(): TextLayoutResult? {
        val action = config.getOrNull(SemanticsActions.GetTextLayoutResult) ?: return null
        val results = mutableListOf<TextLayoutResult>()
        action.action?.invoke(results)
        return results.firstOrNull()
    }

    private fun TvCornerScene.textNode(text: String): SemanticsNode? =
        nodes.firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }

    private fun Rect.holds(inner: Rect, slack: Float = .5f): Boolean =
        inner.left >= left - slack && inner.top >= top - slack && inner.right <= right + slack && inner.bottom <= bottom + slack

    private fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)

    private fun checkSurface(scene: TvCornerScene, surface: CardSurface, size: SettingSize): Float {
        val tagged = assertNotNull(scene.nodes.firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == surface.tag },
            "${surface.what} is drawn at ${size.label}")
        val area = tagged.boundsInRoot
        if (surface != CardSurface.Updating && surface != CardSurface.Allowing) {
            assertTrue(area.left >= 96f - .5f && area.top >= 96f - .5f && area.right <= 1920f - 96f + .5f && area.bottom <= 1080f - 96f + .5f,
                "${surface.what} stays inside the TV edges at ${size.label}: $area")
        }
        if (surface == CardSurface.BothCards) {
            val crash = assertNotNull(scene.bounds("crash-report-prompt"), "the crash card is up with the update card at ${size.label}")
            assertTrue(crash.top >= area.bottom - .5f, "the crash card sits below the update card at ${size.label}: $area, $crash")
            assertTrue(crash.left >= 96f - .5f && crash.right <= 1920f - 96f + .5f && crash.bottom <= 1080f - 96f + .5f,
                "the crash card fits at ${size.label}: $crash")
        }
        val texts = descendants(tagged).filter { it.config.getOrNull(SemanticsProperties.Text)?.isNotEmpty() == true }
        assertTrue(texts.isNotEmpty(), "${surface.what} draws its text at ${size.label}")
        for (node in texts) {
            val value = nodeText(node)
            assertTrue(area.holds(node.boundsInRoot), "${surface.what} at ${size.label} clips '$value': ${node.boundsInRoot} outside $area")
            val layout = assertNotNull(node.layout(), "${surface.what} at ${size.label} lays out '$value'")
            assertFalse(layout.multiParagraph.didExceedMaxLines || (0 until layout.lineCount).any { layout.isLineEllipsized(it) },
                "${surface.what} at ${size.label} truncates '$value'")
        }
        for (label in surface.buttons) {
            val node = assertNotNull(scene.textNode(label), "${surface.what} at ${size.label} shows '$label'")
            val layout = assertNotNull(node.layout(), "${surface.what} at ${size.label} lays out '$label'")
            assertEquals(1, layout.lineCount, "${surface.what} at ${size.label} keeps '$label' on one line")
            assertFalse(layout.multiParagraph.didExceedMaxLines || (0 until layout.lineCount).any { layout.isLineEllipsized(it) },
                "${surface.what} at ${size.label} cuts '$label'")
            val button = scene.nodes.filter { it.config.contains(SemanticsActions.OnClick) && it.boundsInRoot.holds(node.boundsInRoot) }
            assertTrue(button.isNotEmpty(), "${surface.what} at ${size.label} keeps '$label' inside its button")
        }
        val metric = assertNotNull(scene.textNode(surface.metric), "${surface.what} at ${size.label} shows '${surface.metric}'")
        assertEquals(1, assertNotNull(metric.layout(), "${surface.what} at ${size.label} lays out '${surface.metric}'").lineCount,
            "${surface.what} at ${size.label} keeps '${surface.metric}' on one line")
        return metric.boundsInRoot.height
    }

    @Test fun everyCardAndTheUpdatingScreenFollowTheTvTextSize() {
        val failures = mutableListOf<String>()
        for (surface in CardSurface.entries) {
            scene().use { scene ->
                val outcome = runCatching {
                    scene.show(surface)
                    var atDefault = 0f
                    var previous = 0f
                    for (size in SettingSize.entries) {
                        scene.display.change(TvDisplayPreferences(textSize = size.label))
                        scene.frames(30)
                        scene.capture("${surface.file}-${size.label.lowercase()}")
                        runCatching {
                            val height = checkSurface(scene, surface, size)
                            if (size == SettingSize.Default) {
                                atDefault = height
                            } else {
                                val expected = atDefault * size.scale
                                val slack = maxOf(3f, atDefault * .08f)
                                assertTrue(kotlin.math.abs(height - expected) <= slack,
                                    "${surface.what} text height at ${size.label} is $height, expected $expected from $atDefault")
                            }
                            assertTrue(height > previous, "${surface.what} grows from the previous size at ${size.label}: $height vs $previous")
                            previous = height
                        }.exceptionOrNull()?.let { failures += "${surface.what} at ${size.label}: ${it.message}" }
                    }
                }
                outcome.exceptionOrNull()?.let { failures += "${surface.what}: ${it.message}" }
            }
        }
        assertEquals(emptyList(), failures)
    }

    @Test fun aChangedSizeAppliesToACardInTheNextFrame() {
        val failures = mutableListOf<String>()
        for (surface in listOf(CardSurface.UpdateCard, CardSurface.UpdateRequired, CardSurface.CrashCard)) {
            scene().use { scene ->
                val outcome = runCatching {
                    scene.show(surface)
                    scene.frames(30)
                    val before = assertNotNull(scene.textNode(surface.metric), "${surface.what} shows its title").boundsInRoot.height
                    scene.display.change(TvDisplayPreferences(textSize = SettingSize.Larger.label))
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                    scene.frames(1)
                    val after = assertNotNull(scene.textNode(surface.metric), "${surface.what} keeps its title").boundsInRoot.height
                    assertTrue(after >= before * 1.2f, "${surface.what} grows in the frame the size changes: $before -> $after")
                    checkSurface(scene, surface, SettingSize.Larger)
                }
                outcome.exceptionOrNull()?.let { failures += "${surface.what}: ${it.message}" }
            }
        }
        assertEquals(emptyList(), failures)
    }

    @Test fun nothingStoredAndSignedOutDrawTheNormalSize() {
        val unset = TvDisplayState(decodeTvDisplay(null), Store())
        assertEquals(1f, tvTextScale(unset.value), "an unset preference is the normal size")
        val normalBytes = scene(TvDisplayState(TvDisplayPreferences(), Store())).use { scene ->
            scene.show(CardSurface.CrashCard)
            scene.frames(30)
            scene.pngBytes()
        }
        val unsetBytes = scene(unset).use { scene ->
            scene.show(CardSurface.CrashCard)
            scene.frames(30)
            scene.pngBytes()
        }
        assertTrue(normalBytes.contentEquals(unsetBytes), "an unset preference draws the same pixels as the normal size")

        val signedOutNormal = scene(TvDisplayState(decodeTvDisplay(null), Store())).use { scene ->
            scene.signedOut()
            scene.requiredUpdate(true)
            scene.until("the signed-out update notice") { scene.textNode("Update required") != null }
            scene.frames(30)
            assertNotNull(scene.bounds("app-update-prompt"), "the update-required notice shows on the sign-in screen")
            scene.textNode("Update required")!!.boundsInRoot.height
        }
        val homeNormal = scene().use { scene ->
            scene.show(CardSurface.UpdateRequired)
            scene.frames(30)
            scene.textNode("Update required")!!.boundsInRoot.height
        }
        assertEquals(homeNormal, signedOutNormal, .01f, "the sign-in screen draws the notice at the normal size")

        val signedOutLarger = scene(TvDisplayState(TvDisplayPreferences(textSize = SettingSize.Larger.label), Store())).use { scene ->
            scene.signedOut()
            scene.requiredUpdate(true)
            scene.until("the signed-out update notice") { scene.textNode("Update required") != null }
            scene.frames(30)
            scene.textNode("Update required")!!.boundsInRoot.height
        }
        assertEquals(homeNormal * SettingSize.Larger.scale, signedOutLarger, maxOf(3f, homeNormal * .08f),
            "a stored size applies on the sign-in screen too")
    }
}
