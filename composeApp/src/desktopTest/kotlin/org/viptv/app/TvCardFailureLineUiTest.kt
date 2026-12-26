@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.OfflineStatus
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.components.TvOfflineBanner
import org.viptv.app.connection.Profile
import org.viptv.app.features.home.MediaCard
import org.viptv.app.features.home.TvCatalogCard
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.FailureKind
import org.viptv.app.state.MutationPhase
import org.viptv.app.state.OfflineCause
import org.viptv.app.state.PendingMutation
import org.viptv.app.state.PendingMutations
import org.viptv.app.state.WriteFailure
import org.viptv.app.state.saveTarget
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestTimeout(600)
@RunWith(CaseRunner::class)
class TvCardFailureLineUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val scales = listOf(1f, 1.3f, 2f)
    private val message = "Could not reach your server. Check the connection and try again."
    private val title = "Harbor Lights 1"

    private fun card(id: String, title: String) = Card(MediaIdentity(id, "movie", emptyList()), provider_id = "fixture", title = title,
        badges = emptyList(), description = "Two old friends return to the coast and find the harbour they left is not the one they remember.",
        metadata = CardMetadata(year = 2024, runtime_minutes = 104, genres = listOf("Drama")))

    private fun home(): Pair<HomeSnapshot, Card> {
        val first = card("p1", title)
        val hero = card("hero", "Featured Title")
        val row = HomeRow(id = "popular", title = "Popular", provider_id = "fixture", state = RowState.READY,
            cards = listOf(first) + listOf(2, 3, 4).map { card("p$it", "Harbor Lights $it") })
        return HomeSnapshot(Scope("server", "owner", "12", 1), 1, hero = hero, featured = listOf(hero), rows = listOf(row), complete = true) to first
    }

    private fun failed(target: org.viptv.app.state.MutationTarget) = PendingMutations(mapOf(
        target to PendingMutation(MutationPhase.Failed, WriteFailure(message, FailureKind.NoAnswer))))

    private fun surface(textScale: Float) = TestSurface("tv-$textScale", 960, 540, 2f, FormFactor.Television, tvTextScale = textScale)

    private fun ImageComposeScene.nodes(merged: Boolean = true): List<SemanticsNode> = semanticsOwners.flatMap { it.getAllSemanticsNodes(merged) }

    private fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() +
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun ImageComposeScene.renderFrames(from: Long, count: Int): Long {
        var frame = from
        repeat(count) { renderFrame((frame++) * FRAME_NANOS) }
        return frame
    }

    private fun ImageComposeScene.focusFirstCard(from: Long): Long {
        val shown = renderUntil(from = from, what = "the first row's first card") {
            nodes().any { node -> texts(node).any { it.contains(title) } && node.config.contains(SemanticsActions.RequestFocus) }
        }
        val ready = renderUntil(from = shown, what = "the page's initial focus") {
            nodes().any { it.config.getOrNull(SemanticsProperties.Focused) == true }
        }
        val first = nodes().first { node -> texts(node).any { it.contains(title) } && node.config.contains(SemanticsActions.RequestFocus) }
        assertTrue(first.config[SemanticsActions.RequestFocus].action?.invoke() == true, "$title takes focus")
        val browsing = renderUntil(from = ready, what = "the first card focused while browsing") {
            nodes().any { node -> node.config.getOrNull(SemanticsProperties.Focused) == true && texts(node).any { it.contains(title) } } &&
                nodes().any { node -> texts(node).any { it == "Popular" } }
        }
        return renderFrames(browsing, 60)
    }

    private fun ImageComposeScene.cardNode(): SemanticsNode =
        nodes().first { node -> texts(node).any { it.contains(title) } && node.config.contains(SemanticsActions.RequestFocus) }

    private fun ImageComposeScene.heading(): SemanticsNode =
        nodes().first { node -> texts(node).any { it == "Popular" } }

    private fun ImageComposeScene.failureNodes(): List<SemanticsNode> =
        nodes(merged = false).filter { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == message } == true }

    private fun SemanticsNode.layout(): TextLayoutResult? {
        val action = config.getOrNull(SemanticsActions.GetTextLayoutResult) ?: return null
        val results = mutableListOf<TextLayoutResult>()
        action.action?.invoke(results)
        return results.firstOrNull()
    }

    private fun insideScreen(bounds: Rect, width: Int, height: Int): Boolean =
        bounds.left >= -0.5f && bounds.top >= -0.5f && bounds.right <= width + 0.5f && bounds.bottom <= height + 0.5f

    private fun checkReasonOnScreen(scene: ImageComposeScene, surface: TestSurface, label: String) {
        val nodes = scene.failureNodes()
        assertEquals(1, nodes.size, "$label: one failure line is drawn")
        val node = nodes.single()
        val bounds = node.boundsInRoot
        assertTrue(insideScreen(bounds, surface.width, surface.height), "$label: the reason at $bounds is cut by the screen $surface")
        assertTrue(bounds.width >= node.size.width - 1f && bounds.height >= node.size.height - 1f,
            "$label: the reason at $bounds is clipped from its ${node.size}")
        val layout = assertNotNull(node.layout(), "$label: the reason has a text layout")
        assertTrue(layout.lineCount <= 3, "$label: the reason wraps to ${layout.lineCount} lines")
        assertTrue(layout.multiParagraph.height <= layout.size.height + 1f, "$label: the reason's lines are cut")
    }

    private fun capture(scene: ImageComposeScene, directoryVariable: String, name: String, frame: Long) {
        val directory = System.getenv(directoryVariable) ?: return
        File(directory).mkdirs()
        scene.render(frame * FRAME_NANOS).use { image ->
            image.encodeToData()!!.use { File(directory, "$name.png").writeBytes(it.bytes) }
        }
    }

    @Test @Each("scales") fun theReasonStaysOnScreenWithoutMovingTheShelf(textScale: Float) {
        val surface = surface(textScale)
        val (snapshot, first) = home()
        val target = saveTarget(first)
        var mutations by mutableStateOf(PendingMutations())
        val scene = surface.scene(deterministicImages) { surface.Themed {
            CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(mutations)) {
                Column(Modifier.fillMaxSize()) {
                    TvOfflineBanner(OfflineStatus(OfflineCause.ServerUnreachable, retry = {}), null)
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        TvHomeScreen(snapshot, open = {}, play = {}, retry = {}, navigate = {}, profile = Profile("12", "Parent", null), busy = false)
                    }
                }
            }
        } }
        try {
            var frame = scene.focusFirstCard(0)
            val cardBefore = scene.cardNode().boundsInRoot
            val headingBefore = scene.heading().boundsInRoot
            mutations = failed(target)
            frame = scene.renderUntil(from = frame, what = "the card failure line") { scene.failureNodes().isNotEmpty() }
            frame = scene.renderFrames(frame, 30)
            capture(scene, "VIPTV_CARD_FAILURE_CAPTURE", "tv-home-text-$textScale", frame)
            checkReasonOnScreen(scene, surface, "text $textScale")
            val reason = scene.failureNodes().single()
            assertTrue(reason.boundsInRoot.width > cardBefore.width, "text $textScale: the reason may be wider than the card")
            assertEquals(cardBefore, scene.cardNode().boundsInRoot, "text $textScale: the failure line moves the card")
            assertEquals(headingBefore, scene.heading().boundsInRoot, "text $textScale: the failure line moves the shelf")
        } finally { scene.close() }
    }

    @Test fun theLastCardInARowKeepsItsReasonOnScreen() {
        val surface = surface(2f)
        val lastCard = card("last", title)
        var mutations by mutableStateOf(PendingMutations())
        val scene = ImageComposeScene(surface.width, surface.height, Density(surface.density, surface.fontScale)) {
            ViptvTheme(television = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(mutations)) {
                        Box(Modifier.fillMaxSize()) {
                            TvCatalogCard(lastCard, 0.5f, portrait = true, Modifier.align(Alignment.TopEnd), focused = {}, open = {})
                        }
                    }
                }
            }
        }
        try {
            scene.renderFrames(0, 10)
            val cardBefore = scene.nodes().first { node -> texts(node).any { it.contains(title) } && node.config.contains(SemanticsActions.RequestFocus) }.boundsInRoot
            mutations = failed(saveTarget(lastCard))
            val failed = scene.renderUntil(from = 10, what = "the last card's failure line") { scene.failureNodes().isNotEmpty() }
            scene.renderFrames(failed, 10)
            checkReasonOnScreen(scene, surface, "last card at the right edge")
            val cardAfter = scene.nodes().first { node -> texts(node).any { it.contains(title) } && node.config.contains(SemanticsActions.RequestFocus) }.boundsInRoot
            assertEquals(cardBefore, cardAfter, "the last card does not move")
        } finally { scene.close() }
    }

    @Test fun aCardAtTheBottomEdgeKeepsItsReasonAboveTheEdge() {
        val surface = surface(2f)
        val cardAtBottom = card("bottom", title)
        var mutations by mutableStateOf(PendingMutations())
        val scene = ImageComposeScene(surface.width, surface.height, Density(surface.density, surface.fontScale)) {
            ViptvTheme(television = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(mutations)) {
                        Box(Modifier.fillMaxSize()) {
                            TvCatalogCard(cardAtBottom, 0.5f, portrait = true, Modifier.align(Alignment.BottomEnd), focused = {}, open = {})
                        }
                    }
                }
            }
        }
        try {
            scene.renderFrames(0, 10)
            mutations = failed(saveTarget(cardAtBottom))
            val failed = scene.renderUntil(from = 10, what = "the bottom card's failure line") { scene.failureNodes().isNotEmpty() }
            scene.renderFrames(failed, 10)
            checkReasonOnScreen(scene, surface, "last card at the bottom edge")
        } finally { scene.close() }
    }

    @Test fun mediaCardOnTvDrawsTheSharedFailureLineWithoutMoving() {
        val surface = surface(2f)
        val mediaCard = card("search", title)
        var mutations by mutableStateOf(PendingMutations())
        val scene = ImageComposeScene(surface.width, surface.height, Density(surface.density, surface.fontScale)) {
            ViptvTheme(television = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(mutations)) {
                        Box(Modifier.fillMaxSize()) {
                            MediaCard(mediaCard, width = 106, portrait = true, open = {}, scale = 0.5f, labelScale = 0.85f,
                                modifier = Modifier.align(Alignment.TopEnd))
                        }
                    }
                }
            }
        }
        try {
            scene.renderFrames(0, 10)
            val cardNode = scene.nodes().first { node -> texts(node).any { it.contains(title) } }
            val cardBefore = cardNode.boundsInRoot
            mutations = failed(saveTarget(mediaCard))
            val failed = scene.renderUntil(from = 10, what = "the MediaCard failure line") { scene.failureNodes().isNotEmpty() }
            scene.renderFrames(failed, 10)
            checkReasonOnScreen(scene, surface, "tv MediaCard")
            val reason = scene.failureNodes().single()
            assertTrue(reason.boundsInRoot.width > cardBefore.width, "the MediaCard reason may be wider than the card")
            assertEquals(cardBefore, scene.nodes().first { node -> texts(node).any { it.contains(title) } }.boundsInRoot,
                "the failure line moves the MediaCard")
        } finally { scene.close() }
    }
}
