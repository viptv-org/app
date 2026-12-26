package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.NoticeLayout.Kind
import org.viptv.app.components.isKeyboardFocusVisible
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.AppNotice
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.updates.AppUpdater
import org.viptv.app.updates.AppWithUpdates
import org.viptv.app.updates.UpdateFeeds
import org.viptv.app.updates.UpdateVerificationException
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(120)
@RunWith(CaseRunner::class)
internal class PageUnderCardsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @AfterTest fun close() { scope.cancel() }

    enum class Card(val show: NoticeStage.() -> Unit, val bounds: NoticeStage.() -> Rect?, val on: Set<Kind> = Kind.entries.toSet()) {
        UpdateOffered({ update(downloading = false) }, { tagged("app-update-banner") }),
        UpdateDownloading({ update(downloading = true) }, { tagged("app-update-banner") }),
        UpdateFailed({ updateFailed() }, { tagged("app-update-banner") }),
        UpdateReady({ updateReady() }, { tagged("app-update-banner") }),
        Updated({ updated() }, { tagged("app-updated-notice") }),
        RolledBack({ rolledBack() }, { tagged("app-updated-notice") }),
        ServerNeedsUpdate({ updateRequired(true) }, { tagged("app-update-banner") }),
        CrashReport({ crash(true) }, { tagged("crash-report-banner") }),
        FindingSource({ findingSource(true) }, { tagged("source-reuse-notice") }),
        Toast({ notice(AppNotice("Added to My List", serial = 1)) }, { noticeBounds() }),
        CastMessage({ castTakenOver() }, { castToastBounds() }, on = setOf(Kind.Touch, Kind.Web)),
        CastPlayer({ cast(true) }, { castMiniBounds() }, on = setOf(Kind.Touch, Kind.Web)),
        Offline({ banner(true) }, { bannerBounds() }),
    }

    private fun NoticeStage.wayOut(card: Rect): Rect? {
        val beside = nodes().filter { it.config.getOrNull(SemanticsActions.OnClick) != null && !it.bounds.overlaps(card) }
        return listOf("Movies", "Live", "Search", "Play").firstNotNullOfOrNull { name -> beside.firstOrNull { it.says(name) } }?.bounds
    }

    class Shown(val layout: NoticeLayout, val card: Card) {
        override fun toString() = "$card on ${layout.name}"
    }

    private fun cardsOn(on: (NoticeLayout) -> Boolean) = NoticeLayout.all.filter(on).flatMap { layout ->
        Card.entries.filter { layout.kind in it.on }.map { Shown(layout, it) }
    }
    private val phones = cardsOn { it.kind == Kind.Touch && "tablet" !in it.name }
    private val tablets = cardsOn { "tablet" in it.name }
    private val desktopAndWeb = cardsOn { it.kind in setOf(Kind.Desktop, Kind.Web) && it.name != "desktop-smallest" }

    @Test @Each("phones") fun aPhonePageReactsToATapWhileAnyCardShows(shown: Shown) = theCardLeavesThePageUsable(shown)
    @Test @Each("tablets") fun aTabletPageReactsToATapWhileAnyCardShows(shown: Shown) = theCardLeavesThePageUsable(shown)
    @Test @Each("desktopAndWeb") fun aDesktopOrWebPageReactsToAClickWhileAnyCardShows(shown: Shown) = theCardLeavesThePageUsable(shown)

    private fun theCardLeavesThePageUsable(shown: Shown) = NoticeStage(shown.layout, deterministicImages).use { stage ->
        stage.open(Screen.Home, 1f)
        shown.card.show(stage); stage.frames(3)
        val card = assertNotNull(shown.card.bounds(stage), "no $shown")
        val control = assertNotNull(stage.wayOut(card), "nothing to tap beside $shown at $card")
        val before = stage.controller.state.value
        stage.tap(control.center); stage.frames(2)
        val after = stage.controller.state.value
        assertTrue(after.screen != before.screen || after.findingSources != before.findingSources,
            "a tap at ${control.center} does nothing while $shown shows at $card")
    }

    private inner class Page(val width: Int, val height: Int, val touch: Boolean) : AutoCloseable {
        val platform = FakeUpdatePlatform(feedJson(1301)).apply { downloadGate = CompletableDeferred() }
        val updater = AppUpdater(platform, scope) { UpdateFeeds("https://viptv.example/update.json") }
        var taps = 0
        var ringShown = true
        private var frame = 0L
        private val scene = uiScene(width, height) {
            AppWithUpdates(updater, television = false, promptAllowed = true) {
                ringShown = isKeyboardFocusVisible()
                Box(Modifier.fillMaxSize().background(Palette.background).clickable { taps++ })
            }
        }
        fun frames(count: Int = 3) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
        fun tap(at: Offset) {
            for (type in listOf(PointerEventType.Press, PointerEventType.Release)) {
                scene.sendPointerEvent(type, at, type = if (touch) PointerType.Touch else PointerType.Mouse, timeMillis = frame * 16,
                    button = PointerButton.Primary.takeIf { !touch })
                frames(1)
            }
            frames()
        }
        fun tab() {
            for (type in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) scene.sendKeyEvent(KeyEvent(Key.Tab, type))
            frames()
        }
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
        fun tagged(tag: String) = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }?.boundsInRoot
        fun button(label: String) = nodes().first { it.config.getOrNull(SemanticsActions.OnClick) != null && it.says(label) }.boundsInRoot
        override fun close() = scene.close()
    }

    private val windows = listOf(Triple(390, 844, true), Triple(1280, 800, true), Triple(1280, 800, false), Triple(1440, 900, false))
    private val cards = mapOf<String, Page.() -> Unit>(
        "offer" to { updater.foreground(playing = false) },
        "download" to { updater.foreground(playing = false); updater.accept() },
        "failure" to { platform.downloadGate = null; platform.downloadOutcomes += UpdateVerificationException("damaged"); updater.foreground(playing = false); updater.accept() },
        "ready" to { platform.verified += 1301; updater.foreground(playing = false) },
        "updated" to { updater.announceUpdated("0.1.1301") },
        "rolled back" to { updater.announceRolledBack("0.1.1301", 1301) })

    private fun onEachCard(check: Page.(name: String, card: Rect) -> Unit) {
        for ((width, height, touch) in windows) for ((name, show) in cards) Page(width, height, touch).use { page ->
            page.show(); page.frames()
            page.check("$name at ${width}x$height ${if (touch) "touch" else "mouse"}",
                assertNotNull(page.tagged("app-update-banner") ?: page.tagged("app-updated-notice"), name))
        }
    }

    @Test fun anUpdateCardTakesOnlyTheTapsOnIt() = onEachCard { name, card ->
        tap(Offset(width / 2f, 40f))
        assertEquals(1, taps, "$name: the page above the card")
        tap(Offset(width / 2f, card.bottom + 6f))
        assertEquals(2, taps, "$name: the page under the card")
        tap(Offset(card.left + 6f, card.center.y))
        assertEquals(2, taps, "$name: the card itself")
        if (tagged("app-update-banner") == null) return@onEachCard
        tap(button(if ("download" in name) "Hide" else "Later").center)
        assertNull(tagged("app-update-banner"), "$name: its button")
        assertEquals(2, taps, "$name: its button")
    }

    @Test fun thePageAndTheCardShareOneKeyboardFocus() = onEachCard { name, card ->
        tab()
        assertTrue(ringShown, "$name: Tab shows the focus ring")
        tap(Offset(width / 2f, 40f))
        assertFalse(ringShown, "$name: a tap on the page hides it")
        tab()
        assertTrue(ringShown, "$name: Tab shows it again")
        tap(Offset(card.left + 6f, card.center.y))
        assertFalse(ringShown, "$name: a tap on the card hides it")
    }
}

private fun SemanticsNode.says(label: String): Boolean = label() == label || children.any { it.says(label) }

private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
    ?: config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("")
