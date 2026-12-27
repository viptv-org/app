package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.viptv.app.components.PageBackGlyphTag
import org.viptv.app.components.PageBackTag
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.player.PlaybackInput
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.math.abs
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class PlayerFailureHeaderPlaceTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val card = Card(MediaIdentity("header-title", "series", emptyList()), provider_id = "addon:7",
        title = "A Title", subtitle = "S1 E4 · Episode Four", badges = emptyList())
    private val input = PlaybackInput("film", "https://media.example/film", durationMillis = 1_800_000)

    private data class Layout(val name: String, val width: Int, val height: Int)
    private val layouts = listOf(Layout("phone portrait", 390, 844), Layout("phone landscape", 844, 390), Layout("tablet", 1280, 800))
    private val replacementPages = listOf(PlaybackFailure.Failed, PlaybackFailure.NotReady, PlaybackFailure.DownloadIncomplete)

    private data class Place(val back: Rect, val glyph: Rect, val title: Rect, val subtitle: Rect) {
        override fun toString() = "back=$back glyph=$glyph title=$title subtitle=$subtitle"
        fun sameAs(other: Place) = same(back, other.back) && same(glyph, other.glyph) && same(title, other.title) && same(subtitle, other.subtitle)
    }

    @Test fun thePagesThatReplaceThePlayerKeepItsArrowAndTitlePlace() {
        val wrong = mutableListOf<String>()
        for (layout in layouts) for (topInset in listOf(0.dp, 24.dp)) for (fontScale in listOf(1f, 2f)) {
            val at = "${layout.name}, inset $topInset, text $fontScale"
            val player = place(layout, null, topInset, fontScale)
            for (failure in replacementPages) {
                val page = place(layout, failure, topInset, fontScale)
                if (!player.sameAs(page)) wrong += "$at, $failure: player $player, page $page"
            }
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    private fun place(layout: Layout, failure: PlaybackFailure?, topInset: Dp, fontScale: Float): Place {
        val scene = uiScene(layout.width, layout.height, Density(1f, fontScale)) {
            ViptvTheme(television = false) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerScreen(input = input, paused = false, toggle = {}, observe = {}, close = {}, title = card,
                        phone = true, tvExtras = TvPlaybackExtras(), failure = failure, failedSource = "Harbor 1080p",
                        controlInsets = WindowInsets(0.dp, topInset, 0.dp, 0.dp), surface = { _, _, _, _, _, _ -> })
                }
            }
        }
        try {
            var time = 0L
            repeat(40) { scene.renderFrame(time); time += FRAME_NANOS }
            val nodes = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            fun tagged(tag: String) = assertNotNull(nodes.firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }?.boundsInRoot,
                "${layout.name} failure=$failure: no $tag; saw ${nodes.mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { t -> t.text } }}")
            fun text(value: String) = assertNotNull(nodes.firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == value } == true }?.boundsInRoot,
                "${layout.name} failure=$failure: no \"$value\"")
            return Place(tagged(PageBackTag), tagged(PageBackGlyphTag), text(card.title), text(card.subtitle!!))
        } finally { scene.close() }
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private companion object {
        fun same(first: Rect, second: Rect) = abs(first.left - second.left) <= 1f && abs(first.top - second.top) <= 1f &&
            abs(first.right - second.right) <= 1f && abs(first.bottom - second.bottom) <= 1f
    }
}
