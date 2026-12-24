@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.components.LOAD_RETRY
import org.viptv.app.features.details.DetailGoBack
import org.viptv.app.features.details.DetailLoading
import org.viptv.app.features.details.TvDetailsScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.MediaIdentity

@TestTimeout(300)
class TvDetailsFailureUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val title = DetailSnapshot(Card(identity = MediaIdentity("harbour-lights", "series", emptyList()), provider_id = "preview",
        title = "Harbour Lights", subtitle = "Series · 2026 · Drama", badges = listOf("HD"),
        metadata = CardMetadata(year = 2026, genres = listOf("Drama"), cast = listOf("Ada Quill", "Tomas Reed", "Mina Vale")),
        description = "A quiet coastal town keeps its own hours, and the lighthouse keeper knows every one of them. " +
            "When the lamp goes dark for a night, the harbour finds out how much it leaned on the light."), episodes = emptyList())

    private var detail by mutableStateOf<DetailSnapshot?>(null)
    private var busy by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var retried = 0
    private var focusManager: FocusManager? = null

    private inner class Page(val surface: TestSurface, val scene: ImageComposeScene) {
        var frame = 0L

        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        fun focused(): SemanticsNode? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        fun shows(text: String) = nodes().any { label(it).contains(text) }

        suspend fun until(what: String, condition: () -> Boolean) {
            frame = scene.awaitRender(from = frame, what = "${surface.name}: $what", condition = condition)
        }

        suspend fun focuses(text: String) {
            until("focus on $text, whole on the page") {
                focused()?.let { label(it).contains(text) && whole(it) } == true
            }
        }

        fun press(key: Key) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            if (!consumed) when (key) {
                Key.DirectionUp -> requireNotNull(focusManager).moveFocus(FocusDirection.Up)
                Key.DirectionDown -> requireNotNull(focusManager).moveFocus(FocusDirection.Down)
                Key.DirectionRight -> requireNotNull(focusManager).moveFocus(FocusDirection.Right)
                Key.Enter -> focused()?.config?.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
                else -> Unit
            }
        }

        private fun whole(node: SemanticsNode): Boolean {
            val drawn = node.boundsInRoot
            return drawn.width >= node.size.width - 1f && drawn.height >= node.size.height - 1f
        }
    }

    private fun label(node: SemanticsNode): String =
        (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")

    @Composable
    private fun Screen(canRetry: Boolean) {
        focusManager = LocalFocusManager.current
        TvDetailsScreen(detail, busy, error, sources = {}, back = {},
            retry = if (canRetry) ({ retried++; busy = true; error = null }) else null)
    }

    private fun onEveryTv(start: DetailSnapshot?, message: String = FAILURE, canRetry: Boolean = true, check: suspend Page.() -> Unit) = runBlocking {
        for (surface in listOf(Surfaces.tv, Surfaces.tvLargeText)) {
            detail = start; busy = false; error = message; retried = 0
            val scene = surface.scene(deterministicImages) { surface.Themed { Screen(canRetry) } }
            try { Page(surface, scene).check() } finally { scene.close() }
        }
    }

    @Test fun downFromAnyHeroActionReachesTryAgainAndUpReturns() = onEveryTv(title) {
        focuses("Play")
        press(Key.DirectionDown)
        focuses(LOAD_RETRY)
        press(Key.DirectionUp)
        focuses("Play")
        press(Key.DirectionRight)
        until("focus beside Play") { focused()?.let { !label(it).contains("Play") } == true }
        press(Key.DirectionDown)
        focuses(LOAD_RETRY)
    }

    @Test fun aLongMessageStillShowsTheWholeButton() = onEveryTv(title, message = List(12) { FAILURE }.joinToString(" ")) {
        focuses("Play")
        press(Key.DirectionDown)
        focuses(LOAD_RETRY)
    }

    @Test fun tryAgainWaitsWhereItWasPressedAndReturnsWhenItFailsAgain() = onEveryTv(title) {
        focuses("Play")
        press(Key.DirectionDown)
        focuses(LOAD_RETRY)
        press(Key.Enter)
        focuses(DetailLoading)
        assertTrue(!shows(FAILURE))
        press(Key.Enter)
        assertEquals(1, retried)
        busy = false; error = FAILURE
        focuses(LOAD_RETRY)
        press(Key.Enter)
        focuses(DetailLoading)
        assertEquals(2, retried)
        busy = false
        focuses("Play")
    }

    @Test fun aRemoteMovedUpToPlayStaysThereWhenItFailsAgain() = onEveryTv(title) {
        focuses("Play")
        press(Key.DirectionDown)
        focuses(LOAD_RETRY)
        press(Key.Enter)
        focuses(DetailLoading)
        press(Key.DirectionUp)
        focuses("Play")
        busy = false; error = FAILURE
        until("the message returns") { shows(FAILURE) }
        focuses("Play")
        press(Key.DirectionDown)
        focuses(LOAD_RETRY)
    }

    @Test fun aFailureWithoutARetryLeavesFocusOnTheHero() = onEveryTv(title, canRetry = false) {
        focuses("Play")
        press(Key.DirectionDown)
        until("the message") { shows(FAILURE) }
        focuses("Play")
        assertTrue(!shows(LOAD_RETRY))
    }

    @Test fun theWholePageFailureFocusesTryAgainEachTimeAndPlayOnceItLoads() = onEveryTv(null) {
        focuses(LOAD_RETRY)
        assertNotNull(nodes().firstOrNull { label(it) == DetailGoBack })
        press(Key.Enter)
        until("the remote on the loading page") { !shows(LOAD_RETRY) && focused() != null }
        busy = false; error = FAILURE
        focuses(LOAD_RETRY)
        press(Key.Enter)
        until("the remote on the loading page") { !shows(LOAD_RETRY) && focused() != null }
        assertEquals(2, retried)
        busy = false; detail = title
        focuses("Play")
    }

    private companion object {
        const val FAILURE = "The provider couldn’t load this title’s episodes."
    }
}
