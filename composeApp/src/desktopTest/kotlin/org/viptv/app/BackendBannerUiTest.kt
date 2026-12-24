package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.components.OfflineBanner
import org.viptv.app.components.OfflineStatus
import org.viptv.app.components.TvOfflineBanner
import org.viptv.app.state.CHANGE_SERVER
import org.viptv.app.state.OFFLINE_CHECKING
import org.viptv.app.state.OFFLINE_NO_SERVER_ONLY
import org.viptv.app.state.OFFLINE_RETRY
import org.viptv.app.state.OfflineCause
import org.viptv.app.components.pointerClickable
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class BackendBannerUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Probe(val scene: ImageComposeScene) {
        private var frame = 0L
        fun frames(count: Int = 8) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun texts() = nodes().map(::text).filter { it.isNotEmpty() }
        fun card() = requireNotNull(nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "offline-banner" }) {
            "the banner is not on screen"
        }
        fun click(label: String) {
            val node = nodes().last {
                it.config.contains(SemanticsActions.OnClick) && (text(it) == label || it.children.any { child -> text(child) == label })
            }
            tap(node.boundsInRoot.center)
        }
        fun tap(at: Offset) {
            scene.sendPointerEvent(PointerEventType.Press, at)
            scene.sendPointerEvent(PointerEventType.Release, at)
            frames()
        }
    }

    private fun bannerScene(width: Int, height: Int, television: Boolean, status: OfflineStatus, page: () -> Unit) =
        ImageComposeScene(width, height, Density(1f)) {
            ViptvTheme(television) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    Box(Modifier.fillMaxSize().pointerClickable { page() })
                    if (television) TvOfflineBanner(status, null) else OfflineBanner(status, if (status.downloads) ({}) else null)
                }
            }
        }

    @Test fun phoneAndDesktopShowTheSharedServerDownBannerWithRetryAndNoDismiss() {
        for ((width, height) in listOf(390 to 844, 1280 to 900, 1440 to 900)) {
            var retried = 0
            var page = 0
            val scene = bannerScene(width, height, television = false,
                OfflineStatus(OfflineCause.ServerUnreachable, retry = { retried++ }, downloads = false), page = { page++ })
            try {
                val probe = Probe(scene); probe.frames()
                val texts = probe.texts()
                assertTrue(OFFLINE_NO_SERVER_ONLY in texts, "$width: the shared message is on screen: $texts")
                assertTrue(texts.none { "Downloads" in it }, "$width: a layout without Downloads never mentions them: $texts")
                assertTrue("Dismiss" !in texts, "$width: the banner has no Dismiss")
                val card = probe.card().boundsInRoot
                assertTrue(card.width <= 520.5f, "$width: the banner keeps its width cap (${card.width})")
                assertTrue(card.bottom <= height && card.top >= 0f, "$width: the banner is inside the page")
                probe.tap(Offset(width / 2f, height - 40f))
                assertEquals(1, page, "$width: the page beside the banner still takes taps")
                probe.click(OFFLINE_RETRY)
                assertEquals(1, retried, "$width: Retry asks the server")
            } finally { scene.close() }
        }
    }

    @Test fun theBannerLeadsToAnotherServerOnEveryLayout() {
        for ((width, height) in listOf(360 to 800, 390 to 844, 834 to 1112, 1280 to 900, 1920 to 1080)) for (downloads in listOf(true, false)) {
            var changed = 0
            val scene = bannerScene(width, height, television = width == 1920,
                OfflineStatus(OfflineCause.ServerUnreachable, retry = {}, downloads = downloads, changeServer = { changed++ }), page = {})
            try {
                val probe = Probe(scene); probe.frames()
                val action = probe.nodes().last { it.config.contains(SemanticsActions.OnClick) && probe.text(it) == CHANGE_SERVER }.boundsInRoot
                val card = probe.card().boundsInRoot
                assertTrue(card.contains(action.topLeft) && action.right <= card.right && action.bottom <= card.bottom, "$width: $action is inside $card")
                probe.click(CHANGE_SERVER)
                assertEquals(1, changed, "$width: the action answers")
            } finally { scene.close() }
        }
    }

    @Test fun retryReadsCheckingWhileItChecks() {
        val scene = bannerScene(390, 844, television = false,
            OfflineStatus(OfflineCause.ServerUnreachable, retrying = true, retry = {}, downloads = false), page = {})
        try {
            val probe = Probe(scene); probe.frames()
            assertTrue(OFFLINE_CHECKING in probe.texts())
        } finally { scene.close() }
    }

    @Test fun televisionShowsTheSameMessageAndRetryWithoutCoveringThePage() {
        var retried = 0
        var page = 0
        val scene = bannerScene(1920, 1080, television = true,
            OfflineStatus(OfflineCause.ServerUnreachable, retry = { retried++ }, downloads = false), page = { page++ })
        try {
            val probe = Probe(scene); probe.frames()
            val texts = probe.texts()
            assertTrue(OFFLINE_NO_SERVER_ONLY in texts, "the shared message is on screen: $texts")
            assertTrue("Dismiss" !in texts)
            val card = probe.card().boundsInRoot
            assertTrue(card.height < 1080f * 0.5f, "the banner covers a strip, not the page (${card.height})")
            probe.tap(Offset(960f, 900f))
            assertEquals(1, page, "the page under the banner still takes taps")
            probe.click(OFFLINE_RETRY)
            assertEquals(1, retried)
        } finally { scene.close() }
    }
}
