@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.OFFLINE_BANNER_TAG
import org.viptv.app.features.continuewatching.REMOVE_CONTINUE_LABEL
import org.viptv.app.features.home.CANCEL_LABEL
import org.viptv.app.features.home.MARK_WATCHED_LABEL
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.FailureKind
import org.viptv.app.state.Screen
import org.viptv.app.state.continueTarget
import org.viptv.app.state.navigate
import org.viptv.app.state.open
import org.viptv.app.state.saveTarget
import org.viptv.app.state.watchedTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val TOAST_TAG = "notice-toast"
private const val RETRY_LIBRARY = "PUT /api/profiles/1/library"
private const val RETRY_CORRECTION = "PUT /api/profiles/1/progress/correct"

@TestTimeout(600)
@RunWith(CaseRunner::class)
class TvCardFailureToastTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val scales = listOf(1f, 1.3f, 2f)

    private fun surface(scale: Float) = when (scale) {
        1f -> Surfaces.tv
        1.3f -> Surfaces.tvLargeText
        else -> TestSurface("tv-text-$scale", 960, 540, 2f, FormFactor.Television, tvTextScale = scale)
    }

    private fun app(surface: TestSurface, server: RetryServer = RetryServer(), check: RetryApp.() -> Unit) =
        RetryApp(surface, images, server = server, density = 1f).use { it.frames(10); it.check() }

    private fun RetryApp.holdUntil(opens: String) {
        scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
        until(opens) { control(opens) != null }
        scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
        frames(10)
    }

    private fun RetryApp.openTitleMenu(title: String) {
        reach(title)
        when {
            surface.television -> { control("Harbor Lights 2")?.let(::focus); reach(title); holdUntil(CANCEL_LABEL) }
            else -> { holdUntil(CANCEL_LABEL) }
        }
        frames(20)
    }

    private fun RetryApp.tagBounds(tag: String): Rect? {
        val node = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag } ?: return null
        return node.boundsInRoot
    }

    private fun RetryApp.toastTextNodes(text: String): List<SemanticsNode> = lines().filter { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
    }

    private fun RetryApp.toastText(): String? {
        val toast = lines().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == TOAST_TAG } ?: return null
        fun collect(node: SemanticsNode): List<String> =
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::collect)
        return collect(toast).filterNot { it == "Retry" || it == "Undo" }.joinToString(" ")
    }

    private fun RetryApp.shelfSnapshot(): List<Pair<String, Rect>> {
        val nodes = lines().filter { node ->
            node.layoutInfo.isPlaced &&
                !generateSequence(node) { it.parent }.any { it.config.getOrNull(SemanticsProperties.TestTag) == TOAST_TAG }
        }
        val headingTop = nodes.filter { node -> label(node) == "Popular" || label(node) == "Continue Watching" }
            .minOfOrNull { it.boundsInRoot.top } ?: 0f
        val snapshot = nodes.mapNotNull { node ->
            val label = label(node)
            val shelf = label.contains("Harbor Lights") || label == "Movie" || label == "Popular" || label == "Continue Watching"
            if (!shelf || node.boundsInRoot.top < headingTop - .5f) return@mapNotNull null
            if (!node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty()) return@mapNotNull null
            label to node.boundsInRoot
        }
        return snapshot.sortedWith(compareBy({ it.first }, { it.second.top }, { it.second.left }))
    }

    private fun RetryApp.failure(target: org.viptv.app.state.MutationTarget, kind: FailureKind = FailureKind.NoAnswer) {
        until("the failure") { state.mutations.failed(target)?.kind == kind }
        clock.settle()
        frames(40)
    }

    private fun RetryApp.layoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        return assertNotNull(results.firstOrNull(), "the text lays out: ${label(node)}")
    }

    @Test fun aFailedSaveOnATvCardSaysWhyInTheToastWithoutMovingTheShelf() = app(surface(1f), RetryServer().apply { continueRow = true }) {
        server.unreachable = { it.startsWith(RETRY_LIBRARY) }
        list(Screen.Home)
        val before = shelfSnapshot()
        openTitleMenu(FIRST_CARD)
        tap("Add to My List")
        failure(saveTarget(firstCard))
        val expected = "Could not add $FIRST_CARD to My List. Try again."
        assertEquals(expected, toastText(), "the toast names the title")
        assertEquals(before, shelfSnapshot(), "the shelf does not move")
    }

    @Test fun aFailedWatchedChangeSaysWhyInTheToastWithoutMovingTheShelf() = app(surface(1f), RetryServer().apply { continueRow = true }) {
        server.unreachable = { it.startsWith(RETRY_CORRECTION) }
        list(Screen.Home)
        val before = shelfSnapshot()
        openTitleMenu(FIRST_CARD)
        tap(MARK_WATCHED_LABEL)
        failure(watchedTarget(firstCard))
        assertEquals("Could not mark $FIRST_CARD watched. Try again.", toastText())
        assertEquals(before, shelfSnapshot(), "the shelf does not move")
    }

    @Test fun aFailedContinueRemovalSaysWhyInTheToastWithoutMovingTheShelf() = app(surface(1f), RetryServer().apply { continueRow = true }) {
        server.unreachable = { it.startsWith(VISIBILITY) }
        list(Screen.Home)
        val before = shelfSnapshot()
        openTitleMenu(FIRST_CARD)
        tap(REMOVE_CONTINUE_LABEL)
        until("the question") { control("Remove") != null }
        tap("Remove")
        failure(continueTarget(firstCard))
        assertEquals("Could not remove $FIRST_CARD from Continue Watching. Try again.", toastText())
        assertEquals(before, shelfSnapshot(), "the shelf does not move")
    }

    @Test fun theToastNamesTheCardWhenTheRemoteMovedOnBeforeTheAnswer() = app(surface(1f)) {
        server.unreachable = { it.startsWith(RETRY_LIBRARY) }
        list(Screen.Home)
        openTitleMenu(FIRST_CARD)
        var moved: List<Pair<String, Rect>> = emptyList()
        held {
            tap("Add to My List")
            until("the write to run") { state.mutations.isPending(saveTarget(firstCard)) }
            reach("Harbor Lights 2")
            until("the second card focused") { focused().singleOrNull()?.contains("Harbor Lights 2") == true }
            frames(30)
            moved = shelfSnapshot()
        }
        failure(saveTarget(firstCard))
        assertEquals("Could not add $FIRST_CARD to My List. Try again.", toastText())
        assertTrue(focused().singleOrNull()?.contains("Harbor Lights 2") == true, "the remote stays on the second card: ${focused()}")
        assertEquals(moved, shelfSnapshot(), "the failure does not move the shelf")
    }

    @Test fun withTheOfflineBannerUpTheToastDoesNotOverlapIt() = app(surface(1f)) {
        server.unreachable = { it.startsWith(RETRY_LIBRARY) }
        list(Screen.Home)
        controller.mutable.value = state.copy(backendUnreachableSince = 1_760_000_000_000L, backendRetrySeconds = 20)
        frames(20)
        until("the offline banner") { tagBounds(OFFLINE_BANNER_TAG) != null }
        openTitleMenu(FIRST_CARD)
        tap("Add to My List")
        failure(saveTarget(firstCard))
        until("the toast") { tagBounds(TOAST_TAG) != null }
        frames(20)
        val banner = assertNotNull(tagBounds(OFFLINE_BANNER_TAG))
        val toast = assertNotNull(tagBounds(TOAST_TAG))
        assertTrue(!toast.deflate(.5f).overlaps(banner), "the toast $toast overlaps the banner $banner")
        assertTrue(toast.top >= banner.bottom - .5f, "the toast sits below the banner: $toast vs $banner")
        val area = surface(1f)
        assertTrue(toast.left >= 0f && toast.top >= 0f && toast.right <= area.widthDp + .5f && toast.bottom <= area.heightDp + .5f,
            "the toast is on screen: $toast")
        assertEquals("Could not add $FIRST_CARD to My List. Try again.", toastText())
    }

    @Test fun anOpenTitleMenuShowsTheReasonAndThereIsNoToast() = app(surface(1f)) {
        server.unreachable = { it.startsWith(RETRY_LIBRARY) }
        list(Screen.Home)
        openTitleMenu(FIRST_CARD)
        held {
            tap("Add to My List")
            until("the write to run") { state.mutations.isPending(saveTarget(firstCard)) }
            openTitleMenu(FIRST_CARD)
            until("Saving in the menu") { says("Saving…") }
        }
        failure(saveTarget(firstCard))
        assertNull(tagBounds(TOAST_TAG), "no toast while the title menu is open")
        assertNull(state.notice, "no notice while the title menu is open")
        val reason = assertNotNull(state.mutations.failure(saveTarget(firstCard)))
        assertTrue(says(reason), "the menu shows the reason: $reason")
        tap(CANCEL_LABEL)
        frames(10)
        openTitleMenu(FIRST_CARD)
        assertTrue(says(reason), "reopening the title menu still shows the reason")
        assertNull(tagBounds(TOAST_TAG), "reopening the title menu shows no toast")
    }

    @Test fun theDetailsButtonsKeepTheirLineAndDoNotToast() = app(surface(1f)) {
        server.unreachable = { it.startsWith(RETRY_LIBRARY) }
        controller.open(server.card("movie", 0))
        until("the title") { !state.busy && control("Add to My List") != null }
        frames(20)
        tap("Add to My List")
        failure(saveTarget(server.card("movie", 0)))
        assertNull(state.notice, "Details does not toast")
        assertNull(tagBounds(TOAST_TAG), "no toast on Details")
        val reason = assertNotNull(state.mutations.failure(saveTarget(server.card("movie", 0))))
        assertTrue(says(reason), "the Details line stays: $reason")
    }

    @Test @Each("scales") fun aLongTitleShowsTheEndOfTheToast(textScale: Float) {
        val long = "The Remarkably Long Night of the Very Last Train Out of Town"
        val server = RetryServer().apply { says = { long } }
        app(surface(textScale), server) {
            server.unreachable = { it.startsWith(RETRY_LIBRARY) }
            controller.navigate(Screen.Home)
            until("the card") { !state.busy && nodes().any { it.config.contains(SemanticsActions.OnClick) && label(it).contains("Harbor Lights 1") } }
            frames(20)
            val card = nodes().first { it.config.contains(SemanticsActions.OnClick) && label(it).contains("Harbor Lights 1") }
            nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && label(it).contains("Harbor Lights 2") }?.let(::focus)
            focus(card)
            holdUntil(CANCEL_LABEL)
            frames(20)
            tap("Add to My List")
            failure(saveTarget(server.card("movie", 0)))
            until("the toast") { tagBounds(TOAST_TAG) != null }
            frames(20)
            val toast = assertNotNull(toastText())
            assertTrue(toast.contains("…"), "the long title is shortened in the toast: $toast")
            assertTrue(toast.endsWith("Try again."), "the toast keeps its end: $toast")
            val node = assertNotNull(toastTextNodes(toast).firstOrNull(), "the toast text node")
            val layout = layoutOf(node)
            assertTrue(!layout.hasVisualOverflow && !layout.isLineEllipsized(layout.lineCount - 1),
                "at text $textScale the toast is cut: $layout")
            val last = layout.layoutInput.text.text.substring(layout.getLineStart(layout.lineCount - 1), layout.getLineEnd(layout.lineCount - 1))
            assertTrue(last.contains("again."), "at text $textScale the last line reads “$last”")
            val bounds = node.boundsInRoot
            val area = surface(textScale)
            assertTrue(bounds.left >= 0f && bounds.top >= 0f && bounds.right <= area.widthDp + .5f &&
                bounds.bottom <= area.heightDp + .5f, "at text $textScale the toast is on screen: $bounds")
        }
    }

    @Test fun capturesTheFailureToastAtEachTextSize() {
        val failures = mutableListOf<String>()
        for (scale in scales) {
            val surface = surface(scale)
            val app = RetryApp(surface, images, density = surface.density)
            try {
                app.server.unreachable = { it.startsWith(RETRY_LIBRARY) }
                app.list(Screen.Home)
                app.openTitleMenu(FIRST_CARD)
                app.tap("Add to My List")
                app.failure(saveTarget(firstCard))
                app.until("the toast") { app.tagBounds(TOAST_TAG) != null }
                app.frames(20)
                app.capture("home-card-save-toast-text-$scale")
                val text = app.toastText().orEmpty()
                if (text != "Could not add $FIRST_CARD to My List. Try again.") failures += "text $scale: “$text”"
            } finally { app.close() }
        }
        val surface = surface(1f)
        val app = RetryApp(surface, images, density = surface.density)
        try {
            app.server.unreachable = { it.startsWith(RETRY_LIBRARY) }
            app.list(Screen.Home)
            app.controller.mutable.value = app.state.copy(backendUnreachableSince = 1_760_000_000_000L, backendRetrySeconds = 20)
            app.frames(20)
            app.until("the offline banner") { app.tagBounds(OFFLINE_BANNER_TAG) != null }
            app.openTitleMenu(FIRST_CARD)
            app.tap("Add to My List")
            app.failure(saveTarget(firstCard))
            app.until("the toast") { app.tagBounds(TOAST_TAG) != null }
            app.frames(20)
            app.capture("home-card-save-toast-banner")
            if (app.tagBounds(TOAST_TAG) == null) failures += "banner capture has no toast"
        } finally { app.close() }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
