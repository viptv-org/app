package org.viptv.app.features.live

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.DeterministicImageLoaderRule
import org.viptv.app.Surfaces
import org.viptv.app.TestSurface
import org.viptv.app.UiThreadRule
import org.viptv.app.renderUntil
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.LiveChannel
import org.viptv.engine.wire.LiveProgram
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TvChannelBannerUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val origin = 1_796_869_800_000L
    private val now = origin + 24 * 60_000L

    private fun channel(number: Long, name: String) = LiveSurfChannel(
        LiveChannel("ch-$number", "conn", Card(MediaIdentity("ch-$number", "channel", emptyList()), provider_id = "conn", title = name, badges = emptyList()),
            group_name = "ESPN+"), number)

    private val programme = LiveProgram("p", "Bethesda vs. Sacramento State", start_millis = origin - 20 * 60_000L, end_millis = origin + 100 * 60_000L)

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun node(scene: ImageComposeScene, match: (String) -> Boolean): SemanticsNode =
        nodes(scene).first { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { match(it.text) } }
    private fun bounds(scene: ImageComposeScene, match: (String) -> Boolean): Rect = node(scene, match).boundsInRoot
    private fun whole(scene: ImageComposeScene, match: (String) -> Boolean): Boolean {
        val layouts = mutableListOf<TextLayoutResult>()
        node(scene, match).config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single().let { it.multiParagraph.intrinsics.maxIntrinsicWidth <= it.size.width + 1 }
    }

    private fun check(surface: TestSurface) {
        val scene = surface.scene(images) {
            surface.Themed { Box(Modifier.fillMaxSize()) {
                TvChannelBanner(channel(145, "ESPN+ 145 · Bethesda vs. Sacramento State"), channel(802, "TSN+ 7 · 2026 Global Lacrosse Games: Canada vs USA"),
                    listOf(programme), now, 1f, Modifier.align(Alignment.BottomCenter))
            } }
        }
        try {
            scene.renderUntil(what = "the banner") { runCatching { bounds(scene) { it.endsWith("min left") } }.isSuccess }
            val start = bounds(scene) { it == liveTimeAt(programme.start_millis, false) }
            val end = bounds(scene) { it == liveTimeAt(programme.end_millis, false) }
            val left = bounds(scene) { it.endsWith("min left") }
            val last = bounds(scene) { it.startsWith("Last") }
            listOf(liveTimeAt(programme.start_millis, false), liveTimeAt(programme.end_millis, false), "min left").forEach { label ->
                assertTrue(whole(scene) { it.endsWith(label) }, "$surface: \"$label\" is laid out whole")
            }
            assertTrue(end.width >= start.width * .9f, "$surface: the end time keeps its width ($end vs start $start)")
            assertTrue(left.left >= end.right && left.width > end.width, "$surface: minutes left follow the end time unsquashed ($left after $end)")
            assertTrue(left.right <= last.left, "$surface: the progress row stays clear of the last-channel chip ($left vs $last)")
        } finally { scene.close() }
    }

    @Test fun aChannelWithNothingOnTitlesTheBannerLiveInsteadOfItsName() {
        val name = "MSG Sportsnet 2"
        val scene = Surfaces.tv.scene(images) {
            Surfaces.tv.Themed { Box(Modifier.fillMaxSize()) { TvChannelBanner(channel(3760, name), null, emptyList(), now, 1f, Modifier.align(Alignment.BottomCenter)) } }
        }
        try {
            scene.renderUntil(what = "the banner") { runCatching { bounds(scene) { it == "Live" } }.isSuccess }
            val texts = nodes(scene).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
            assertEquals(1, texts.count { it == name }, "the name shows once, in the [name] [detail] line: $texts")
            val header = bounds(scene) { it == name }
            val live = bounds(scene) { it == "Live" }
            assertTrue(live.top >= header.bottom, "● Live · [detail] is the title under the name line ($live vs $header)")
            assertTrue(texts.none { it.endsWith("min left") }, "no bar or times without a programme: $texts")
        } finally { scene.close() }
    }

    @Test fun aShortNameShowsWholeWhenTheLineHasRoom() {
        for (surface in listOf(Surfaces.tv, Surfaces.tvLargeText)) {
            val scene = surface.scene(images) {
                surface.Themed { Box(Modifier.fillMaxSize()) {
                    TvChannelBanner(channel(3760, "MSG Sportsnet 2"), channel(7, "TSN 7"), listOf(programme), now, 1f, Modifier.align(Alignment.BottomCenter))
                } }
            }
            try {
                scene.renderUntil(what = "the banner") { runCatching { bounds(scene) { it == "MSG Sportsnet 2" } }.isSuccess }
                assertTrue(whole(scene) { it == "MSG Sportsnet 2" }, "$surface: the name is laid out whole beside its detail")
            } finally { scene.close() }
        }
    }

    @Test fun theProgressRowKeepsEveryLabelWhole() {
        check(Surfaces.tv)
        check(Surfaces.tvLargeText)
    }
}
