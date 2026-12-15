package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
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
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class LiveGuideBatchingUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val clock = LiveClock(originMillis = 1_796_869_800_000, nowMillis = 1_796_871_240_000)

    private fun channel(index: Int) = LiveChannel(
        Card(MediaIdentity("ch-$index", "live", emptyList()), provider_id = "m3u:1", title = "Channel $index", badges = emptyList()),
        number = "${index + 1}", category = "News", id = "ch-$index",
    )

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun texts(scene: ImageComposeScene): List<String> =
        nodes(scene).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }

    @Test fun everyDesktopSurfaceLoadsTheVisibleGuideWindowInOneBatchWithoutPerChannelRequests() {
        for (surface in listOf(Surfaces.tablet, Surfaces.desktop1280, Surfaces.desktop1440, Surfaces.web)) {
            val single = mutableListOf<String>()
            val batches = mutableListOf<List<String>>()
            val channels = List(80, ::channel)
            var frame = 0L
            val scene = surface.scene(deterministicImages) {
                surface.Themed {
                    CompositionLocalProvider(LocalLiveClock provides clock) {
                        LiveScreen(channels, false, 0, 30, {}, guideRequested = { single += it.id },
                            guidesWanted = { batches += it.map(LiveChannel::id) })
                    }
                }
            }
            try {
                frame = scene.renderUntil(from = frame, what = "${surface.name} visible guide batch") { batches.isNotEmpty() }
                val first = batches.first()
                assertTrue(first.size > 1, "${surface.name}: the whole visible window loads in one batch, not just channel 0: $first")
                assertEquals((0 until first.size).map { "ch-$it" }, first, "${surface.name}: the first batch covers the visible window from channel 0")
                assertTrue("ch-0" in first && "ch-1" in first, "${surface.name}: the batch includes the first rows: $first")
                assertEquals(emptyList(), single, "${surface.name}: opening the guide never triggers per-channel requests")

                val scroll = nodes(scene).filter {
                    it.config.contains(SemanticsActions.ScrollBy) && it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
                }.maxBy { it.boundsInRoot.height }
                assertTrue(scroll.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 4000f), "${surface.name}: the guide scrolls")
                frame = scene.renderUntil(from = frame, what = "${surface.name} the scrolled guide batch") { batches.size > 1 }
                val scrolled = batches.last()
                assertTrue(scrolled.first() != "ch-0", "${surface.name}: scrolling loads the newly visible window: $scrolled")
                assertTrue(scrolled.size > 1, "${surface.name}: the scrolled window loads as one batch: $scrolled")
                assertEquals(emptyList(), single, "${surface.name}: scrolling never triggers per-channel requests")
            } finally { scene.close() }
        }
    }

    @Test fun desktopGuideDoesNotRefetchWhenGuidesArrive() {
        for (surface in listOf(Surfaces.tablet, Surfaces.desktop1280, Surfaces.web)) {
            var channels by mutableStateOf(List(12, ::channel))
            val batches = mutableListOf<List<String>>()
            var frame = 0L
            val scene = surface.scene(deterministicImages) {
                surface.Themed {
                    CompositionLocalProvider(LocalLiveClock provides clock) {
                        LiveScreen(channels, false, 0, 30, {}, guidesWanted = { batches += it.map(LiveChannel::id) })
                    }
                }
            }
            try {
                frame = scene.renderUntil(from = frame, what = "${surface.name} the first guide batch") { batches.isNotEmpty() }
                assertEquals(1, batches.size)
                channels = channels.mapIndexed { index, channel ->
                    channel.copy(programs = listOf(LiveProgram("p-$index", "Programme $index", 0, 60)))
                }
                frame = scene.renderUntil(from = frame, what = "${surface.name} the arriving programmes") { texts(scene).contains("Programme 0") }
                repeat(20) { scene.render(frame++ * 16_666_667L).close() }
                assertEquals(1, batches.size, "${surface.name}: arriving guides do not trigger another batch request")
            } finally { scene.close() }
        }
    }
}
