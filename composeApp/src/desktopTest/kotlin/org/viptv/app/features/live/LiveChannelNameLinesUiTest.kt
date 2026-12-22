package org.viptv.app.features.live

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Rule
import org.viptv.app.DeterministicImageLoaderRule
import org.viptv.app.Surfaces
import org.viptv.app.TestSurface
import org.viptv.app.UiThreadRule
import org.viptv.app.renderUntil
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertTrue

class LiveChannelNameLinesUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val longName = "TSN+ 6 · 2026 Global Lacrosse Games: Canada vs USA, Semi-final Two, Live from the Lakeside Arena"

    private val channels = listOf(
        LiveChannel(Card(MediaIdentity("tsn6", "live", emptyList()), provider_id = "xtream:1", title = "TSN+ | Event 6 | 6PM", badges = emptyList()),
            number = "6", category = "TSN+", id = "tsn6", displayName = longName,
            programs = listOf(LiveProgram("p", "2026 Global Lacrosse Games: Canada vs USA", -10, 150))),
        LiveChannel(Card(MediaIdentity("cbs", "live", emptyList()), provider_id = "xtream:1", title = "CBS News", badges = emptyList()),
            number = "3625", category = "News", id = "cbs", programs = listOf(LiveProgram("d", "The Daily Report", -30, 30))),
    )

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun layout(node: SemanticsNode): TextLayoutResult =
        mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()

    private fun check(surface: TestSurface) {
        val scene = surface.scene(images) {
            surface.Themed { CompositionLocalProvider(LocalLiveClock provides LiveClock(1_796_869_800_000, 1_796_871_240_000)) {
                LiveScreen(channels, surface.television, 0, 24, {})
            } }
        }
        try {
            scene.renderUntil(what = "the long channel name") { nodes(scene).any { named(it) } }
            val named = nodes(scene).filter(::named)
            assertTrue(named.isNotEmpty(), "$surface: the channel name is shown")
            named.forEach { node ->
                val text = layout(node)
                val limit = if (text.layoutInput.text.text == longName || surface.compact) 2 else 1
                assertTrue(text.lineCount <= limit, "$surface: \"${text.layoutInput.text.text}\" takes ${text.lineCount} lines, at most $limit")
            }
        } finally { scene.close() }
    }

    private fun named(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.contains(longName) }

    @Test fun channelNamesStayWithinTheirLinesOnEveryLayout() {
        listOf(Surfaces.phone, Surfaces.tablet, Surfaces.desktop1280, Surfaces.desktop1440).forEach(::check)
    }
}
