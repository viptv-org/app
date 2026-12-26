package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import org.viptv.app.features.home.TvHomeShelf
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import org.junit.Rule
import kotlin.test.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvShelfFocusRegressionTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private fun cards(count: Int) = (1..count).map { index ->
        Card(MediaIdentity("tt$index", "series", emptyList()), provider_id = "simkl",
            title = "Title $index", subtitle = "S1 E$index", badges = emptyList())
    }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }

    private fun focused(scene: ImageComposeScene): SemanticsNode? =
        nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }

    private fun text(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
            .ifBlank { node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty() }

    private fun press(scene: ImageComposeScene, key: Key) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
    }

    private fun focusCard(scene: ImageComposeScene, label: String): Boolean {
        val node = nodes(scene).firstOrNull { text(it).contains(label) && it.config.contains(SemanticsActions.RequestFocus) }
            ?: return false
        return node.config[SemanticsActions.RequestFocus].action?.invoke() ?: false
    }

    private fun visibleCards(scene: ImageComposeScene): List<SemanticsNode> =
        nodes(scene).filter { text(it).startsWith("Title ") && it.config.contains(SemanticsActions.RequestFocus) }
            .sortedBy { it.boundsInRoot.left }

    private fun focusNode(node: SemanticsNode): Boolean =
        node.config[SemanticsActions.RequestFocus].action?.invoke() ?: false

    @Test fun f_leftWalkAfterLongRunKeepsFocusOnScreen() = onEdt {
        val first = FocusRequester()
        var frame = 0L
        var stranded = 0
        val scene = uiScene(900, 400) { ViptvTheme(true) {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                TvHomeShelf(
                    row = HomeRow(id = "continue", title = "Continue Watching", provider_id = "simkl",
                        state = RowState.READY, cards = cards(18)),
                    scale = 1f, first = first, up = {}, focus = {}, open = {},
                    modifier = Modifier.padding(top = 40.dp),
                )
            }
        } }
        fun render(n: Int = 4) = repeat(n) { scene.renderFrame(frame++ * 16_666_667L) }
        suspend fun idle(what: String = "an idle shelf", condition: () -> Boolean = { true }) {
            frame = scene.awaitRender(from = frame, what = what) { !scene.hasInvalidations() && condition() }
        }
        try {
            render(8); idle()
            first.requestFocus(); render(4)
            repeat(24) {
                val next = visibleCards(scene).lastOrNull() ?: return@repeat
                if (text(next).startsWith("Title 18")) return@repeat
                focusNode(next)
                frame = scene.awaitRender(from = frame, what = "focus on '${text(next)}'") { !scene.hasInvalidations() && focused(scene)?.let(::text) == text(next) }
            }
            repeat(30) {
                val prev = visibleCards(scene).firstOrNull() ?: return@repeat
                focusNode(prev)
                frame = scene.awaitRender(from = frame, what = "focus on '${text(prev)}'") { !scene.hasInvalidations() && focused(scene)?.let(::text) == text(prev) }
            }
            render(12); idle()
            val node = focused(scene) ?: error("no focus after walking back")
            assertTrue(text(node).contains("Title 1"), "expected the first card focused, got '${text(node)}'")
            val bounds = node.boundsInRoot
            assertTrue(bounds.left >= 90f, "first card left edge ${bounds.left} is outside the 96dp inset")
            assertTrue(bounds.right <= 910f, "first card right edge ${bounds.right} is outside the viewport")
        } finally { scene.close() }
    }

    @Test fun g_returnDownResumesTheCardTheViewerLeft() = onEdt {
        val first = FocusRequester()
        val resume = FocusRequester()
        val hero = FocusRequester()
        var frame = 0L
        val scene = uiScene(1920, 400) { ViptvTheme(true) {
            Column(Modifier.fillMaxSize().background(Palette.background)) {
                androidx.compose.foundation.layout.Box(Modifier.height(40.dp).fillMaxWidth()
                    .focusRequester(hero).focusable()) { }
                TvHomeShelf(
                    row = HomeRow(id = "continue", title = "Continue Watching", provider_id = "simkl",
                        state = RowState.READY, cards = cards(12)),
                    scale = 1f, first = first, up = { hero.requestFocus() }, focus = {}, open = {},
                    resume = resume,
                )
            }
        } }
        fun render(n: Int = 4) = repeat(n) { scene.renderFrame(frame++ * 16_666_667L) }
        suspend fun idle(what: String = "an idle shelf", condition: () -> Boolean = { true }) {
            frame = scene.awaitRender(from = frame, what = what) { !scene.hasInvalidations() && condition() }
        }
        try {
            render(8); idle()
            first.requestFocus(); render(4)
            assertTrue(focusCard(scene, "Title 3"), "Title 3 must be focusable")
            render(6); idle("focus on Title 3") { focused(scene)?.let(::text)?.contains("Title 3") == true }
            hero.requestFocus(); render(4)
            resume.requestFocus(); render(8); idle()
            val back = focused(scene) ?: error("no focus after returning")
            assertTrue(text(back).contains("Title 3"),
                "returning from the billboard must resume the card the viewer left, got '${text(back)}'")
        } finally { scene.close() }
    }
}