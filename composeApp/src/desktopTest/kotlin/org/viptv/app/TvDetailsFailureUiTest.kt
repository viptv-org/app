@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.features.details.DetailGoBack
import org.viptv.app.features.details.DetailTryAgain
import org.viptv.app.features.details.DetailUnavailableTitle
import org.viptv.app.features.details.TvDetailsScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewTvDetails
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.DetailSnapshot

@TestTimeout(300)
class TvDetailsFailureUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val surfaces = listOf(Surfaces.tv, Surfaces.tvLargeText)
    private var focusManager: FocusManager? = null

    @Composable
    private fun Page(detail: DetailSnapshot?, retry: (() -> Unit)?) {
        Box(Modifier.fillMaxSize().background(Palette.background)) {
            focusManager = LocalFocusManager.current
            TvDetailsScreen(detail, busy = false, error = FAILURE, sources = {}, extras = PreviewTvDetails.movieExtras,
                retry = retry, back = {})
        }
    }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }

    private fun label(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private fun control(scene: ImageComposeScene, text: String): SemanticsNode? =
        nodes(scene).firstOrNull { it.config.contains(SemanticsActions.OnClick) && label(it).contains(text) }

    private fun layout(node: SemanticsNode): TextLayoutResult? {
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult) ?: return null
        val results = mutableListOf<TextLayoutResult>()
        action.action?.invoke(results)
        return results.singleOrNull()
    }

    private fun focused(scene: ImageComposeScene): SemanticsNode? =
        nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }

    private fun visible(node: SemanticsNode, surface: TestSurface): Boolean {
        val b = node.boundsInRoot
        return b.width > 0f && b.height > 0f && b.left >= -1f && b.top >= -1f &&
            b.right <= surface.width + 1f && b.bottom <= surface.height + 1f
    }

    private fun press(scene: ImageComposeScene, key: Key, focusManager: FocusManager) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        if (!consumed) when (key) {
            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
            Key.Enter -> focused(scene)?.config?.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
            else -> Unit
        }
    }

    private fun sizes(scene: ImageComposeScene, surface: TestSurface, message: String?, failures: MutableList<String>) {
        val scale = surface.widthDp / 1920f
        if (message != null) {
            val node = assertNotNull(nodes(scene).firstOrNull { label(it) == message }, "${surface.name}: '$message' is drawn")
            val fontSize = assertNotNull(layout(node)?.layoutInput?.style?.fontSize, "${surface.name}: '$message' reports its font size")
            val expected = 24f * scale
            if (fontSize.value < expected - .01f)
                failures += "${surface.name}: '$message' is ${fontSize.value} sp, expected at least $expected sp"
        }
        val again = assertNotNull(control(scene, DetailTryAgain), "${surface.name}: $DetailTryAgain is drawn")
        val minimumHeight = 72f * scale * surface.density
        if (again.boundsInRoot.height < minimumHeight - 1f)
            failures += "${surface.name}: $DetailTryAgain is ${again.boundsInRoot.height}px tall, expected at least $minimumHeight"
    }

    @Test fun theInlineFailureUsesTheTvTextAndButtonSizes() = runBlocking {
        val failures = mutableListOf<String>()
        for (surface in surfaces) {
            val scene = surface.scene(deterministicImages) { surface.Themed { Page(PreviewTvDetails.movie, {}) } }
            try {
                scene.awaitRender(what = "${surface.name} inline failure") {
                    control(scene, DetailTryAgain) != null && nodes(scene).any { label(it) == FAILURE }
                }
                sizes(scene, surface, FAILURE, failures)
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun theFullPageFailureUsesTheSharedTvSizesAndFocusesTryAgain() = runBlocking {
        val failures = mutableListOf<String>()
        for (surface in surfaces) {
            val scene = surface.scene(deterministicImages) { surface.Themed { Page(null, {}) } }
            try {
                scene.awaitRender(what = "${surface.name} full page failure") {
                    control(scene, DetailTryAgain) != null && nodes(scene).any { label(it) == DetailUnavailableTitle } &&
                        focused(scene)?.let { label(it).contains(DetailTryAgain) } == true
                }
                sizes(scene, surface, FAILURE, failures)
                val title = assertNotNull(nodes(scene).firstOrNull { label(it) == DetailUnavailableTitle })
                val scale = surface.widthDp / 1920f
                val fontSize = assertNotNull(layout(title)?.layoutInput?.style?.fontSize)
                if (fontSize.value < 40f * scale - .01f)
                    failures += "${surface.name}: '$DetailUnavailableTitle' is ${fontSize.value} sp, expected at least ${40f * scale} sp"
                if (focused(scene)?.let { label(it).contains(DetailTryAgain) } != true)
                    failures += "${surface.name}: $DetailTryAgain is not focused on the full page failure"
                if (control(scene, DetailGoBack) == null)
                    failures += "${surface.name}: $DetailGoBack is not drawn on the full page failure"
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun downFromTheHeroReachesTryAgainAndThePressLandsFocusOnSomethingVisible() = runBlocking {
        val failures = mutableListOf<String>()
        for (surface in surfaces) {
            var retried = 0
            val scene = surface.scene(deterministicImages) { surface.Themed { Page(PreviewTvDetails.movie, { retried++ }) } }
            try {
                val fm = requireNotNull(focusManager)
                var frame = scene.awaitRender(what = "${surface.name} hero focused") {
                    focused(scene)?.let(::label)?.contains("Play") == true
                }
                press(scene, Key.DirectionDown, fm)
                frame = scene.awaitRender(from = frame, what = "${surface.name} $DetailTryAgain focused") {
                    focused(scene)?.let(::label)?.contains(DetailTryAgain) == true
                }
                press(scene, Key.Enter, fm)
                frame = scene.awaitRender(from = frame, what = "${surface.name} focus after retry") {
                    retried == 1 && focused(scene) != null
                }
                val landed = assertNotNull(focused(scene), "${surface.name}: nothing is focused after $DetailTryAgain")
                if (!visible(landed, surface))
                    failures += "${surface.name}: focus landed on '${label(landed)}' at ${landed.boundsInRoot}, outside the page"
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private companion object {
        const val FAILURE = "The provider couldn’t load this title’s episodes."
    }
}
