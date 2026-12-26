package org.viptv.app

import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.*
import org.viptv.app.features.home.HomeScreen
import org.viptv.app.state.Screen
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import java.io.File
import java.awt.EventQueue
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class HomeRecoveryUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val scope = Scope("local", "device", "one", 1)
    private val card = Card(MediaIdentity("tt1", "movie", emptyList()), provider_id = "simkl", title = "Cached title", badges = emptyList())
    private fun home(rows: List<HomeRow> = emptyList()) = HomeSnapshot(scope, 1, rows = rows, complete = true)
    private val row = HomeRow(id = "saved", title = "Your titles", provider_id = "simkl", state = RowState.READY, cards = listOf(card))

    @Test fun heroLessReadyHomeFocusesShelfAndUpReturnsToVisibleNavigationWithoutRefocusingShelf() {
        var snapshot by mutableStateOf(home(listOf(row)))
        var back: (() -> Unit)? = null
        val scene = uiScene(1920, 1080) { ViptvTheme(true) {
            HomeScreen(snapshot, true, {}, {}, busy = false, backChanged = { back = it })
        } }
        try {
            var frame = awaitState(scene, "Initial shelf focus", 0) { cardFocused(scene) && back != null }
            assertEquals(true, action(scene, "Cached title").config.getOrNull(SemanticsProperties.Focused))
            assertNotNull(back)
            scene.sendKeyEvent(KeyEvent(Key.DirectionUp, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.DirectionUp, KeyEventType.KeyUp))
            frame = awaitState(scene, "Up reaches navigation", frame) { navigationSearchFocused(scene) && back == null }
            assertTrue(navigationSearchFocused(scene)); assertNull(back)
            snapshot = snapshot.copy(revision = 2); scene.renderFrame(frame * FRAME_NANOS)
            assertTrue(navigationSearchFocused(scene), "Home recomposition must not trap focus back in the shelf")
            capture(scene, "tv-home-no-hero-navigation")
        } finally { scene.close() }
    }

    @Test fun heroLessReadyHomeBackReturnsToVisibleNavigation() {
        var back: (() -> Unit)? = null
        val scene = uiScene(1920, 1080) { ViptvTheme(true) {
            HomeScreen(home(listOf(row)), true, {}, {}, busy = false, backChanged = { back = it })
        } }
        try {
            val frame = awaitState(scene, "Initial shelf Back action", 0) { cardFocused(scene) && back != null }
            assertNotNull(back).invoke()
            awaitState(scene, "Back reaches navigation", frame) { navigationSearchFocused(scene) && back == null }
            assertTrue(navigationSearchFocused(scene)); assertNull(back)
        } finally { scene.close() }
    }

    @Test fun heroLessHomeWaitsForReadyShelfAfterPendingOrFailedLeadingRows() {
        for (leading in listOf(RowState.PENDING, RowState.FAILED)) {
            val snapshot = home(listOf(row.copy(id = "leading", cards = emptyList(), state = leading), row))
            val scene = uiScene(1920, 1080) { ViptvTheme(true) {
                HomeScreen(snapshot, true, {}, {}, busy = false)
            } }
            try {
                awaitState(scene, "Leading $leading row attaches and focuses READY target", 0) { cardFocused(scene) }
                assertEquals(true, action(scene, "Cached title").config.getOrNull(SemanticsProperties.Focused), "Leading $leading row must not leave the lazy target unattached")
            } finally { scene.close() }
        }
    }

    @Test fun tvInitialFailureFocusesRetryAndRecoversWithoutAnEndlessLoadingState() {
        var snapshot by mutableStateOf<HomeSnapshot?>(null)
        var error by mutableStateOf<String?>("Could not reach your server. Check the connection and try again.")
        var busy by mutableStateOf(false); var retried = 0
        val scene = uiScene(1920, 1080) { ViptvTheme(true) {
            HomeScreen(snapshot, true, {}, { retried++; busy = true; error = null }, busy = busy, error = error)
        } }
        try {
            scene.renderUntil { nodes(scene).any { text(it) == "Try again" && it.config.getOrNull(SemanticsProperties.Focused) == true } }
            assertEquals(true, action(scene, "Try again").config.getOrNull(SemanticsProperties.Focused))
            assertEquals(1, nodes(scene).count { text(it) == error }, "the request's message is the block's body, once")
            capture(scene, "tv-home-failure")
            click(scene, "Try again"); scene.renderUntil { "Try again" !in labels(scene) }
            assertEquals(1, retried)
            assertFalse(nodes(scene).any { text(it) == "Try again" }, "a retry in flight draws the skeleton, not a disabled action")
            snapshot = home(); busy = false; error = null
            scene.renderUntil { nodes(scene).any { text(it) == "Open settings" && it.config.getOrNull(SemanticsProperties.Focused) == true } }
            assertFalse(nodes(scene).any { text(it) == "Couldn’t load Home" })
            assertEquals(true, action(scene, "Open settings").config.getOrNull(SemanticsProperties.Focused))
        } finally { scene.close() }
    }

    @Test fun completeEmptyTvHomeDistinguishesUnconfiguredCatalogsFromEmptyResults() {
        var snapshot by mutableStateOf(home()); var destination: Screen? = null; var retried = 0
        val scene = uiScene(1920, 1080) { ViptvTheme(true) {
            HomeScreen(snapshot, true, {}, { retried++ }, navigate = { destination = it }, busy = false)
        } }
        try {
            click(scene, "Open settings"); assertEquals(Screen.Settings, destination)
            assertTrue(nodes(scene).any { text(it) == "No catalogs are available." }); capture(scene, "tv-home-unconfigured")
            snapshot = home(listOf(row.copy(state = RowState.EMPTY, cards = emptyList()))); scene.renderUntil { "No titles yet" in labels(scene) }
            assertTrue(nodes(scene).any { text(it) == "No titles yet" }); click(scene, "Try again"); assertEquals(1, retried)
            assertFalse(nodes(scene).any { text(it) == "No catalogs are available." }); capture(scene, "tv-home-empty")
        } finally { scene.close() }
    }

    @Test fun phoneRefreshFailureRetainsCachedShelfWithNoPageState() {
        val scene = uiScene(390, 844) { ViptvTheme {
            HomeScreen(home(listOf(row)), false, {}, {}, busy = false, error = "Could not refresh these titles.")
        } }
        try {
            scene.renderUntil { "Your titles" in labels(scene) }
            assertTrue(nodes(scene).any { text(it) == "Your titles" })
            assertFalse(nodes(scene).any { text(it) == "Could not refresh these titles." }, "a refresh keeps the shown data with no error")
            assertFalse(nodes(scene).any { text(it) == "Try again" })
            capture(scene, "phone-home-cached-error")
        } finally { scene.close() }
    }

    @Test fun cachedTvHomeKeepsItsHeroWithNoPageState() {
        val scene = uiScene(1920, 1080) { ViptvTheme(true) {
            HomeScreen(home(listOf(row)).copy(hero = card), true, {}, {}, busy = false,
                error = "Could not refresh these titles.")
        } }
        try {
            scene.renderUntil { "Cached title" in labels(scene) && "Your titles" in labels(scene) }
            assertTrue(nodes(scene).any { text(it) == "Cached title" }, "the hero stays")
            assertTrue(nodes(scene).any { text(it) == "Your titles" }, "the rows stay")
            assertFalse(nodes(scene).any { text(it) == "Try again" }, "a failed refresh is not the page state")
            assertFalse(nodes(scene).any { text(it) == "Could not refresh these titles." })
            capture(scene, "tv-home-cached-error")
        } finally { scene.close() }
    }

    @Test fun allFailedTvCatalogsFocusRetryWithoutATopLevelTransportError() {
        var retried = 0
        val scene = uiScene(1920, 1080) { ViptvTheme(true) {
            HomeScreen(home(listOf(row.copy(state = RowState.FAILED, cards = emptyList()))), true, {}, { retried++ }, busy = false)
        } }
        try {
            scene.renderUntil { nodes(scene).any { text(it) == "Try again" && it.config.getOrNull(SemanticsProperties.Focused) == true } }
            assertEquals(true, action(scene, "Try again").config.getOrNull(SemanticsProperties.Focused))
            assertTrue(nodes(scene).any { text(it) == "Couldn’t load Home" })
            capture(scene, "tv-home-all-catalogs-failed"); click(scene, "Try again"); assertEquals(1, retried)
        } finally { scene.close() }
    }

    @Test fun idleHomeWithoutSnapshotOffersRecoveryOnPhoneAndTv() {
        for (tv in listOf(false, true)) {
            var retried = 0
            val scene = uiScene(if (tv) 1920 else 390, if (tv) 1080 else 844) { ViptvTheme(tv) {
                HomeScreen(null, tv, {}, { retried++ }, busy = false)
            } }
            try { click(scene, "Try again"); assertEquals(1, retried) } finally { scene.close() }
        }
    }

    @Test fun phoneHomeDropsEmptyAndFailedRowsAndShowsARecoveredRow() {
        val ready = row.copy(id = "ready", title = "Saved row")
        val empty = row.copy(id = "empty", title = "Empty row", state = RowState.EMPTY, cards = emptyList())
        val failed = row.copy(id = "failed", title = "Failed row", state = RowState.FAILED, cards = emptyList())
        val pending = row.copy(id = "loading", title = "Loading row", state = RowState.PENDING, cards = emptyList())
        var snapshot by mutableStateOf(home(listOf(empty, ready, failed, pending)))
        val scene = uiScene(390, 844) { ViptvTheme {
            HomeScreen(snapshot, false, {}, {}, busy = false)
        } }
        try {
            scene.renderUntil { "Saved row" in labels(scene) && "Loading row" in labels(scene) }
            assertTrue(labels(scene).contains("Saved row"))
            assertTrue(labels(scene).contains("Loading row"), "pending rows keep their skeleton heading")
            assertFalse(labels(scene).contains("Empty row"), "an empty row must not draw a heading")
            assertFalse(labels(scene).contains("Failed row"), "a failed row must not draw a heading")
            assertFalse(labels(scene).contains("Try again"), "a failed row must not draw a retry")
            capture(scene, "phone-home-hidden-empty-failed")
            snapshot = home(listOf(ready, failed.copy(state = RowState.READY, cards = listOf(card.copy(title = "Recovered title"))), pending))
            scene.renderUntil { "Recovered title" in labels(scene) }
            assertTrue(labels(scene).contains("Failed row"), "a row that loads appears on the next snapshot")
            assertTrue(labels(scene).contains("Recovered title"))
            snapshot = home(listOf(ready, failed.copy(state = RowState.READY, cards = listOf(card.copy(title = "Recovered title"))), pending.copy(state = RowState.FAILED, cards = emptyList())))
            scene.renderUntil { "Loading row" !in labels(scene) }
            assertFalse(labels(scene).contains("Loading row"), "a pending row that fails disappears")
        } finally { scene.close() }
    }

    @Test fun homeWithOnlyHiddenRowsShowsItsExistingEmptyOrErrorState() {
        for (tv in listOf(false, true)) {
            var retried = 0
            val hidden = listOf(
                row.copy(id = "empty", title = "Empty row", state = RowState.EMPTY, cards = emptyList()),
                row.copy(id = "failed", title = "Failed row", state = RowState.FAILED, cards = emptyList()),
            )
            val scene = uiScene(if (tv) 1920 else 390, if (tv) 1080 else 844) { ViptvTheme(tv) {
                HomeScreen(home(hidden), tv, {}, { retried++ }, busy = false)
            } }
            try {
                scene.renderUntil { labels(scene).any { it == "No titles yet" || it == "Couldn’t load Home" } }
                assertFalse(labels(scene).contains("Empty row")); assertFalse(labels(scene).contains("Failed row"))
                assertTrue(labels(scene).any { it == "No titles yet" || it == "Couldn’t load Home" }, "TV=$tv: ${labels(scene)}")
                click(scene, "Try again"); assertEquals(1, retried)
                capture(scene, if (tv) "tv-home-hidden-rows" else "phone-home-hidden-rows")
            } finally { scene.close() }
        }
    }

    @Test fun tvHomeMovesFocusOffARowThatDisappears() {
        val firstCard = card.copy(identity = MediaIdentity("tt-a", "movie", emptyList()), title = "First card")
        val secondCard = card.copy(identity = MediaIdentity("tt-b", "movie", emptyList()), title = "Second card")
        val firstRow = row.copy(id = "first", title = "First row", cards = listOf(firstCard))
        val secondRow = row.copy(id = "second", title = "Second row", cards = listOf(secondCard))
        var snapshot by mutableStateOf(home(listOf(firstRow, secondRow)))
        val scene = uiScene(1920, 1080) { ViptvTheme(true) {
            focusManager = androidx.compose.ui.platform.LocalFocusManager.current
            HomeScreen(snapshot, true, {}, {}, busy = false)
        } }
        try {
            var frame = awaitState(scene, "first row focus", 0) { focusedLabel(scene)?.contains("First card") == true }
            press(scene, Key.DirectionDown)
            frame = awaitState(scene, "second row focus", frame) { focusedLabel(scene)?.contains("Second card") == true }
            snapshot = home(listOf(firstRow, secondRow.copy(state = RowState.FAILED, cards = emptyList())))
            awaitState(scene, "focus returns to the surviving row", frame) { focusedLabel(scene)?.contains("First card") == true }
            assertFalse(labels(scene).contains("Second row")); assertFalse(labels(scene).contains("Try again"))
            capture(scene, "tv-home-focused-row-removed")
        } finally { scene.close() }
    }

    @Test fun tvHomeKeepsFocusOnASurvivingRowWhenARowAboveDisappears() {
        val firstCard = card.copy(identity = MediaIdentity("tt-a", "movie", emptyList()), title = "First card")
        val secondCard = card.copy(identity = MediaIdentity("tt-b", "movie", emptyList()), title = "Second card")
        val firstRow = row.copy(id = "first", title = "First row", cards = listOf(firstCard))
        val secondRow = row.copy(id = "second", title = "Second row", cards = listOf(secondCard))
        var snapshot by mutableStateOf(home(listOf(firstRow, secondRow)))
        val scene = uiScene(1920, 1080) { ViptvTheme(true) {
            focusManager = androidx.compose.ui.platform.LocalFocusManager.current
            HomeScreen(snapshot, true, {}, {}, busy = false)
        } }
        try {
            var frame = awaitState(scene, "first row focus", 0) { focusedLabel(scene)?.contains("First card") == true }
            press(scene, Key.DirectionDown)
            frame = awaitState(scene, "second row focus", frame) { focusedLabel(scene)?.contains("Second card") == true }
            snapshot = home(listOf(firstRow.copy(state = RowState.EMPTY, cards = emptyList()), secondRow))
            awaitState(scene, "the first row disappears", frame) { "First row" !in labels(scene) }
            assertTrue(focusedLabel(scene)?.contains("Second card") == true, "focus left the surviving shelf: ${focusedLabel(scene)}")
            assertFalse(labels(scene).contains("First row"))
            capture(scene, "tv-home-row-above-removed")
        } finally { scene.close() }
    }

    private fun labels(scene: ImageComposeScene) = nodes(scene).map(::text).filter { it.isNotBlank() }
    private fun focusedLabel(scene: ImageComposeScene): String? =
        nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::text)?.takeIf { it.isNotBlank() }
    private var focusManager: androidx.compose.ui.focus.FocusManager? = null
    // Desktop maps no arrow key to a focus move, so an unconsumed D-pad press has to drive the focus manager.
    private fun press(scene: ImageComposeScene, key: Key) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        if (!consumed) requireNotNull(focusManager).moveFocus(when (key) {
            Key.DirectionUp -> androidx.compose.ui.focus.FocusDirection.Up
            Key.DirectionDown -> androidx.compose.ui.focus.FocusDirection.Down
            Key.DirectionLeft -> androidx.compose.ui.focus.FocusDirection.Left
            else -> androidx.compose.ui.focus.FocusDirection.Right
        })
    }

    private fun awaitState(scene: ImageComposeScene, description: String, start: Long, condition: () -> Boolean): Long {
        check(EventQueue.isDispatchThread())
        return scene.renderUntil(from = start, what = description + "; focused=" +
            nodes(scene).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
                .map { text(it) to it.config.getOrNull(SemanticsProperties.ContentDescription) } +
            "; visible texts=" + nodes(scene).map(::text).filter { it.isNotBlank() }, condition = condition)
    }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun cardFocused(scene: ImageComposeScene) = nodes(scene).any {
        text(it) == "Cached title" && it.config.getOrNull(SemanticsProperties.Focused) == true
    }
    private fun navigationSearchFocused(scene: ImageComposeScene) = nodes(scene).any {
        text(it) == "Search" &&
            it.config.getOrNull(SemanticsProperties.Focused) == true
    }
    private fun action(scene: ImageComposeScene, label: String) = nodes(scene).single { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
    private fun click(scene: ImageComposeScene, label: String) {
        scene.clickWhenReady(what = "a clickable '$label'") {
            nodes(scene).firstOrNull { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
        }
    }
    private fun capture(scene: ImageComposeScene, name: String) { System.getenv("VIPTV_HOME_CAPTURE_DIR")?.let { path ->
        File(path).mkdirs(); scene.render(4_000_000_000L).use { image -> image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) } }; pumpSceneEvents()
    } }
}
