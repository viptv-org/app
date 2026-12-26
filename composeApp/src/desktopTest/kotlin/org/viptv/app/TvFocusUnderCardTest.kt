@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.InputPopup
import org.viptv.app.components.TvAction
import org.viptv.app.features.entry.loadAvatarCatalog
import org.viptv.app.features.player.PlaybackSyncOverlay
import org.viptv.app.features.player.SyncKind
import org.viptv.app.player.PlaybackOffsets
import org.viptv.app.player.SubtitleSyncSession
import org.viptv.app.player.TimingOffsets
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.updates.AppUpdater
import org.viptv.app.updates.AppWithUpdates
import org.viptv.app.updates.UpdateFeeds
import org.viptv.engine.wire.Card
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(900)
@RunWith(CaseRunner::class)
internal class TvFocusUnderCardTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val updates = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val surface = if (System.getenv(CAPTURE) == null) TestSurface("tv-1x", 960, 540, 1f, FormFactor.Television) else Surfaces.tv

    @AfterTest fun close() = updates.cancel()

    class Page(val name: String, val open: List<String> = emptyList(), val first: Card? = null, val content: @Composable (TestSurface) -> Unit) {
        override fun toString() = name
    }

    private fun states(pages: List<TvStatePage>) = pages.filter { it.name !in cornerCards }.map { state ->
        Page(state.name, state.open) { surface ->
            surface.Themed { Box(Modifier.fillMaxSize()) { state.content(this, surface.widthDp / 1920f) } }
        }
    }

    private val cornerCards = setOf("update-notice", "crash-notice")

    private val catalog = PageCatalog.on(Surfaces.tv).map { Page(it.name, content = it.content) }
    private val cards = TvCardPages.all.map { page ->
        Page("cards-${page.name}", first = page.focusFirstOf?.invoke(false)) { surface -> surface.Themed { page.content(false) } }
    }
    private val browsing = states(TvStatePages.shell + TvStatePages.lists)
    private val watching = states(TvStatePages.live + TvStatePages.player)
    private val setup = states(TvStatePages.settings + TvStatePages.entry)
    private val withoutAFocusedLook = setOf("pairing", "splash", "live", "settings-sources", "channel-banner")

    @Test @Each("catalog") fun noCatalogPageLooksFocusedUnderTheUpdateCard(page: Page) = assertOnlyTheCardLooksFocused(page)
    @Test @Each("cards") fun noPageOfCardsLooksFocusedUnderTheUpdateCard(page: Page) = assertOnlyTheCardLooksFocused(page)
    @Test @Each("browsing") fun noBrowsingStateLooksFocusedUnderTheUpdateCard(page: Page) = assertOnlyTheCardLooksFocused(page)
    @Test @Each("watching") fun noWatchingStateLooksFocusedUnderTheUpdateCard(page: Page) = assertOnlyTheCardLooksFocused(page)
    @Test @Each("setup") fun noSetupStateLooksFocusedUnderTheUpdateCard(page: Page) = assertOnlyTheCardLooksFocused(page)

    private fun assertOnlyTheCardLooksFocused(page: Page) {
        runBlocking { loadAvatarCatalog() }
        Stage(page).use { stage ->
            assertEquals(emptyList(), stage.problems())
            assertEquals(page.name in withoutAFocusedLook, stage.unlit, "$page shows no focused control to check")
        }
    }

    private inner class Stage(private val page: Page) : AutoCloseable {
        private val updater = AppUpdater(FakeUpdatePlatform(feedJson(1301)).apply { downloadGate = CompletableDeferred() }, updates) {
            UpdateFeeds("https://viptv.example/update.json")
        }
        private var allowed by mutableStateOf(false)
        private var pageFocus: FocusManager? = null
        var unlit = false
            private set
        private var frame = 0L
        private val scene: ImageComposeScene = surface.scene(deterministicImages) {
            AppWithUpdates(updater, television = true, promptAllowed = allowed) {
                pageFocus = LocalFocusManager.current
                page.content(surface)
            }
        }

        private fun settle() = repeat(SETTLE_RENDERS) { frame += SETTLE_STEP; scene.renderFrame(frame * FRAME_NANOS) }

        private fun nodes(owner: Int) = scene.semanticsOwners.toList()[owner].getAllSemanticsNodes(true).filter { it.layoutInfo.isPlaced }
        private fun owners() = scene.semanticsOwners.toList().indices.reversed()
        private fun SemanticsNode.focused() = config.getOrNull(SemanticsProperties.Focused) == true
        private fun SemanticsNode.takesFocus() = config.contains(SemanticsActions.RequestFocus) && boundsInRoot.width > 0f && boundsInRoot.height > 0f
        private fun SemanticsNode.focus() = config[SemanticsActions.RequestFocus].action!!.invoke()
        private fun SemanticsNode.place() = Rect(positionInRoot, size.toSize())
        private fun focusOwner() = owners().firstOrNull { owner -> nodes(owner).any { it.focused() } }
        private fun updateCard(): Rect? = owners().firstNotNullOfOrNull { owner ->
            nodes(owner).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "app-update-prompt" }?.place()
        }

        private fun open() {
            settle()
            page.open.forEach { label ->
                frame = scene.clickWhenReady("'$label' on ${page.name}", from = frame) {
                    scene.semanticsNodes().lastOrNull { it.config.contains(SemanticsActions.OnClick) && it.semanticsLabel().startsWith(label) }
                }
                settle()
            }
            page.first?.let { card -> checkNotNull(TvCardScenes.card(scene, card, blank = false)) { "no ${card.title}" }.focus(); settle() }
            if (focusOwner() == null) {
                owners().firstNotNullOfOrNull { owner -> nodes(owner).firstOrNull { it.takesFocus() } }?.focus()
                settle()
            }
        }

        private fun showCard(): Rect {
            updater.foreground(playing = false)
            allowed = true
            frame = scene.renderUntil(from = frame, what = "the update card over ${page.name}") {
                updateCard() != null && nodes(owners().first()).any { it.focused() }
            }
            settle()
            return checkNotNull(updateCard())
        }

        private fun closeCard() {
            updater.later()
            frame = scene.renderUntil(from = frame, what = "${page.name} without the update card") { updateCard() == null }
            settle()
        }

        private fun shot(name: String): ByteArray {
            scene.capture(CAPTURE, surface, "${page.name}-$name", frame * FRAME_NANOS)
            return scene.render(frame * FRAME_NANOS).use { image -> Bitmap.makeFromImage(image).use { it.readPixels()!! } }
        }

        private fun changed(one: ByteArray, other: ByteArray, x: Int, y: Int): Boolean {
            val at = (y * surface.width + x) * 4
            return (0..2).any { abs((one[at + it].toInt() and 0xFF) - (other[at + it].toInt() and 0xFF)) > SHADE }
        }

        private inner class Look(place: Rect, private val card: Rect, private val calm: List<ByteArray>) {
            private val columns = place.left.toInt().coerceAtLeast(0) until place.right.toInt().coerceAtMost(surface.width)
            private val rows = place.top.toInt().coerceAtLeast(0) until place.bottom.toInt().coerceAtMost(surface.height)

            fun percentChanged(one: ByteArray, other: ByteArray): Float {
                var seen = 0
                var different = 0
                for (y in rows) for (x in columns) {
                    if (x >= card.left && x <= card.right && y >= card.top && y <= card.bottom) continue
                    if (calm.any { changed(calm.first(), it, x, y) }) continue
                    seen++
                    if (changed(one, other, x, y)) different++
                }
                return if (seen == 0) 0f else different * 100f / seen
            }
        }

        fun problems(): List<String> {
            open()
            val owner = focusOwner() ?: return emptyList<String>().also { unlit = true }
            val control = nodes(owner).first { it.focused() }
            val name = "'${control.semanticsLabel().take(40)}'"
            val place = control.place()
            val lit = shot("before")
            val card = showCard().inflate(surface.px(CARD_EDGE))
            val under = shot("under-the-card")
            settle()
            val calm = mutableListOf(under, shot("still-under-the-card"))
            val plain = if (blur(owner, control)) shot("without-focus") else under
            if (plain !== under) {
                control.focus()
                settle()
                if (nodes(owner).any { it.id == control.id && it.focused() && it.place() == place }) calm += shot("focused-again-under-the-card")
            }
            closeCard()
            val look = Look(place.inflate(surface.px(RING_ROOM)), card, calm)
            val before = look.percentChanged(lit, plain)
            if (before <= SAME) {
                unlit = true
                val hidden = place.intersect(card) == place || place.width * place.height >= surface.width * surface.height / 2f
                return if (hidden) emptyList() else listOf("$name does not look focused before the card: $before % at $place")
            }
            val dimmed = look.percentChanged(lit, under)
            val left = look.percentChanged(under, plain)
            return listOfNotNull(
                "$name looks the same with the card over it: $dimmed %".takeIf { dimmed <= SAME },
                "$name keeps part of its focused look under the card: $left % of $before %".takeIf { left > SAME })
        }

        fun looksFocusedAgain(): Boolean {
            open()
            val owner = checkNotNull(focusOwner())
            val place = nodes(owner).first { it.focused() }.place()
            val card = showCard().inflate(surface.px(CARD_EDGE))
            val under = shot("under-the-card")
            closeCard()
            val back = shot("after-the-card")
            return Look(place.inflate(surface.px(RING_ROOM)), card, listOf(under)).percentChanged(under, back) > SAME
        }

        fun synchronizationCloseOnlyAnswersAfterTheCard(closed: () -> Int) {
            fun accept() {
                scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
                settle()
            }
            open()
            showCard()
            accept()
            assertEquals(0, closed(), "The update card owns the remote while shown")
            closeCard()
            accept()
            assertEquals(1, closed(), "Close owns the remote after the update card")
        }

        private fun blur(owner: Int, control: SemanticsNode): Boolean {
            val place = control.place()
            if (owner == 0) checkNotNull(pageFocus).clearFocus(force = true)
            else nodes(owner).firstOrNull { it.takesFocus() && !it.place().overlaps(place) }?.focus() ?: return false
            settle()
            return nodes(owner).none { it.id == control.id && (it.focused() || it.place() != place) }
        }

        override fun close() = scene.close()
    }

    @Test fun theControlLooksFocusedAgainAfterTheCard() {
        val pages = listOf(Page("cards-movies-card0", first = TvCardFixtures.posters(false)[0]) { surface ->
            surface.Themed { TvCardPages.all.single { it.name == "movies-card0" }.content(false) }
        }) + states(TvStatePages.shell + TvStatePages.lists + TvStatePages.settings + TvStatePages.entry)
            .filter { it.name in setOf("offline-page", TvStatePages.CHIPS, "settings-leave-pin", "signin-password", "source-details") }
        assertEquals(6, pages.size)
        assertEquals(emptyList(), pages.filterNot { page -> Stage(page).use { it.looksFocusedAgain() } }.map { it.name })
    }

    @Test fun theUpdateCardTakesAndReturnsSynchronizationFocus() {
        var closed = 0
        val sync = Page("player-sync-close") { surface ->
            surface.Themed {
                PlaybackSyncOverlay(SyncKind.Audio, remember { PlaybackOffsets(TimingOffsets(), SubtitleSyncSession()) },
                    close = { closed++ }, scale = surface.widthDp / 1920f, tv = true)
            }
        }
        Stage(sync).use { stage -> stage.synchronizationCloseOnlyAnswersAfterTheCard { closed } }
        Stage(sync).use { stage -> assertTrue(stage.looksFocusedAgain(), "Close looks focused after the update card leaves") }
    }

    @Test fun onlyTheTopPopupOfAPageLooksFocused() {
        var popups by mutableStateOf(0)
        var frame = 0L
        val scene = surface.scene(deterministicImages) {
            surface.Themed {
                Column {
                    Button("page")
                    if (popups > 0) InputPopup(onDismissRequest = {}) {
                        Box(Modifier.padding(top = 100.dp)) { Button("popup") }
                        if (popups > 1) InputPopup(onDismissRequest = {}) { Box(Modifier.padding(top = 200.dp)) { Button("second popup") } }
                    }
                }
            }
        }
        fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
        fun settle() = repeat(SETTLE_RENDERS) { frame += SETTLE_STEP; scene.renderFrame(frame * FRAME_NANOS) }
        fun focus(tag: String) {
            nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == tag }.config[SemanticsActions.RequestFocus].action!!.invoke()
            settle()
        }
        fun lit(): List<String> = scene.render(frame * FRAME_NANOS).use { image ->
            Bitmap.makeFromImage(image).use { bitmap ->
                nodes().filter { it.config.contains(SemanticsProperties.TestTag) }.filter {
                    val center = Rect(it.positionInRoot, it.size.toSize()).center
                    bitmap.getColor(center.x.toInt(), center.y.toInt()) and 0xFF > 200
                }.map { it.config[SemanticsProperties.TestTag] }
            }
        }
        scene.use {
            settle(); focus("page")
            assertEquals(listOf("page"), lit())
            popups = 1; settle(); focus("popup")
            assertEquals(listOf("popup"), lit(), "one popup")
            popups = 2; settle(); focus("second popup")
            assertEquals(listOf("second popup"), lit(), "a popup of the popup")
            popups = 1; settle()
            assertEquals(listOf("popup"), lit(), "the second popup closed")
            popups = 0; settle()
            assertEquals(listOf("page"), lit(), "both popups closed")
        }
    }

    @Composable private fun Button(tag: String) = TvAction(Modifier.padding(20.dp).size(120.dp, 40.dp).testTag(tag), .5f, activate = {}) {}

    private inline fun ImageComposeScene.use(block: () -> Unit) = try { block() } finally { close() }

    private companion object {
        const val CAPTURE = "VIPTV_TV_FOCUS_CAPTURE_DIR"
        const val SETTLE_RENDERS = 5
        const val SETTLE_STEP = 10L
        const val RING_ROOM = 8f
        const val CARD_EDGE = 16f
        const val SHADE = 10
        const val SAME = .3f
    }
}
