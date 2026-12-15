package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveClock
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.live.LiveScreen
import org.viptv.app.features.live.LocalLiveClock
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvLiveNoticeUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val clock = LiveClock(originMillis = 1_796_869_800_000, nowMillis = 1_796_871_240_000)

    private val channels = listOf(
        LiveChannel(
            Card(MediaIdentity("one", "live", emptyList()), provider_id = "m3u:1", title = "Fixture news", badges = emptyList()),
            number = "1", id = "one", programs = listOf(LiveProgram("p1", "Morning news", 0, 180)),
        ),
        LiveChannel(
            Card(MediaIdentity("two", "live", emptyList()), provider_id = "m3u:1", title = "Fixture sport", badges = emptyList()),
            number = "2", id = "two", programs = listOf(LiveProgram("p2", "Evening match", 0, 180)),
        ),
    )

    private fun sceneContent(statusNotice: String?, noticeRetry: (() -> Unit)?): @androidx.compose.runtime.Composable () -> Unit = {
        ViptvTheme(true) {
            CompositionLocalProvider(LocalLiveClock provides clock) {
                Box(Modifier.fillMaxSize()) {
                    LiveScreen(channels, television = true, start = 0, now = 30, watch = {},
                        statusNotice = statusNotice, noticeRetry = noticeRetry)
                }
            }
        }
    }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun texts(scene: ImageComposeScene): List<String> =
        nodes(scene).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }

    private fun frames(scene: ImageComposeScene, from: Long = 0L, count: Int = 10): Long {
        repeat(count) { scene.render((from + it) * 16_666_667L).close() }
        return from + count
    }

    @Test fun tvLiveShowsTheStatusNoticeAndItsRetryIsFocusableAndActivatable() {
        var retries = 0
        val content = sceneContent("Guide data isn’t available for this source yet.") { retries++ }
        val scene = Surfaces.tv.scene(deterministicImages, content = content)
        try {
            scene.renderUntil(what = "the TV Live notice") { texts(scene).contains("Guide data isn’t available for this source yet.") }
            scene.renderUntil(what = "the TV grid focus") {
                nodes(scene).any { it.config.getOrNull(SemanticsProperties.Focused) == true && it.config.getOrNull(SemanticsProperties.ContentDescription) != null }
            }
            val retry = nodes(scene).single { node ->
                node.config.contains(SemanticsActions.OnClick) && flatten(node).any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Retry" }
                }
            }
            assertTrue(retry.config.contains(SemanticsActions.RequestFocus), "the notice's Retry accepts D-pad focus")
            assertTrue(retry.config[SemanticsActions.RequestFocus].action!!.invoke(), "the notice's Retry takes focus")
            var frame = 0L
            frame = scene.renderUntil(from = frame, what = "the Retry focus") {
                nodes(scene).any { it.config.getOrNull(SemanticsProperties.Focused) == true && flatten(it).any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == "Retry" }
                } }
            }
            scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyUp))
            frame = frames(scene, frame)
            assertEquals(1, retries, "OK on Retry runs the retry action")
            assertTrue(retry.config[SemanticsActions.OnClick].action!!.invoke(), "Retry also handles a pointer click")
            assertEquals(2, retries)
        } finally { scene.close() }
    }

    @Test fun tvLiveNoticeWithoutRetryDrawsNoRetryButton() {
        val content = sceneContent("Could not refresh Live TV.", null)
        val scene = Surfaces.tv.scene(deterministicImages, content = content)
        try {
            scene.renderUntil(what = "the TV Live notice") { texts(scene).contains("Could not refresh Live TV.") }
            assertFalse(texts(scene).contains("Retry"), "a notice without a retry action draws no Retry button")
        } finally { scene.close() }
    }
}
