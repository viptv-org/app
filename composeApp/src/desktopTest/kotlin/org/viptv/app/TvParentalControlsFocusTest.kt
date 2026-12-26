package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.toSize
import kotlinx.serialization.json.*
import org.viptv.app.connection.ApprovedTitle
import org.viptv.app.connection.BlockedTitle
import org.viptv.app.connection.ParentProfileControls
import org.viptv.app.connection.ParentTitleSearch
import org.viptv.app.connection.ParentTitlesState
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.app.features.settings.ParentTitlesSettings
import org.viptv.app.features.settings.TvParentControlsSettings
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.preview.PreviewData
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvParentalControlsFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val controls = mapOf(
        "1" to ParentProfileControls(parentKids(false, 12), false),
        "2" to ParentProfileControls(parentKids(true, 10, "PG-13"), false))

    @Test fun tvParentalRowsTakeFocusAndDpadReachesEveryControl() {
        val snapshot = parentFixture(kids = true, leavePin = true)
        var focusManager: FocusManager? = null
        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(true) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                TvSettingsFixture(local = false, addons = emptyList(), enabled = emptySet(), busy = false, error = null, notice = null,
                    install = {}, toggle = { _, _ -> }, profiles = {}, leave = {}, profile = PreviewData.profile,
                    initialSection = TvSettingsSection.Parental,
                    parental = { first, sidebar, scale -> TvParentControlsSettings(snapshot, controls, false, null, null, 0,
                        {}, {}, { _, _ -> }, { _, _ -> }, { _, _, _ -> }, {}, first, sidebar, scale) })
                focusManager = LocalFocusManager.current
            } }
        }
        try {
            frames(scene, 0)
            assertFocus(scene, "Change parent PIN")
            listOf("Parent", "Set leave PIN", "Child", "Approved and blocked titles", "Set leave PIN").forEach { label ->
                pressDown(scene, focusManager)
                assertFocus(scene, label)
            }
            val rows = nodes(scene).filter { it.config.contains(SemanticsActions.OnClick) }.map(::text)
            assertTrue(rows.any { it.contains("Approved and blocked titles") }, "the kids profile's titles row is reachable: $rows")
            assertTrue(rows.any { it.contains("Set leave PIN") }, "the leave PIN row is reachable: $rows")
            assertTrue(rows.none { it.contains("Remove parent PIN") }, "removing the PIN stays hidden while a profile is restricted: $rows")
            activate(scene, focusManager) { nodes(scene).any { text(it) == "Set Child’s leave PIN" } }
            assertTrue(nodes(scene).any { text(it) == "Set Child’s leave PIN" }, "the leave PIN row opens its dialog")
        } finally { scene.close() }
    }

    @Test fun tvRestrictionsDialogOffersTheServerRatingLimitsAndTheUnratedToggle() {
        val snapshot = parentFixture(kids = true, leavePin = true)
        var focusManager: FocusManager? = null
        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(true) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                TvSettingsFixture(local = false, addons = emptyList(), enabled = emptySet(), busy = false, error = null, notice = null,
                    install = {}, toggle = { _, _ -> }, profiles = {}, leave = {}, profile = PreviewData.profile,
                    initialSection = TvSettingsSection.Parental,
                    parental = { first, sidebar, scale -> TvParentControlsSettings(snapshot, controls, false, null, null, 0,
                        {}, {}, { _, _ -> }, { _, _ -> }, { _, _, _ -> }, {}, first, sidebar, scale) })
                focusManager = LocalFocusManager.current
            } }
        }
        try {
            frames(scene, 0)
            repeat(3) { pressDown(scene, focusManager) }
            assertFocus(scene, "Child")
            activate(scene, focusManager) { nodes(scene).any { text(it) == "Restrictions for Child" } }
            val labels = nodes(scene).map(::text)
            assertTrue(labels.any { it == "PG-13" }, "the server's movie labels are drawn: $labels")
            assertTrue(labels.any { it == "TV-14" }, "the server's series labels are drawn")
            assertTrue(labels.any { it.contains("Allow titles with no rating") }, "the unrated toggle is drawn")
            assertTrue(nodes(scene).any { text(it).contains("PG-13") && it.config.contains(SemanticsActions.OnClick) })
            assertTrue(nodes(scene).any { text(it).contains("TV-14") && it.config.contains(SemanticsActions.OnClick) })
            assertTrue(nodes(scene).any { text(it) == "Save restrictions" && it.config.contains(SemanticsActions.OnClick) })
        } finally { scene.close() }
    }

    @Test fun tvApprovedTitlesPageTakesFocusWhenTheRowOpensIt() {
        val snapshot = parentFixture(kids = true)
        val titles = mutableStateOf<ParentTitlesState?>(null)
        var focusManager: FocusManager? = null
        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(true) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                TvSettingsFixture(local = false, addons = emptyList(), enabled = emptySet(), busy = false, error = null, notice = null,
                    install = {}, toggle = { _, _ -> }, profiles = {}, leave = {}, profile = PreviewData.profile,
                    initialSection = TvSettingsSection.Parental,
                    parental = { first, sidebar, scale ->
                        val open = titles.value
                        if (open != null) ParentTitlesSettings(open, false, null, { titles.value = null }, {}, {}, { _, _ -> }, {}, {}, {}, {}, first, television = true, scale = scale)
                        else TvParentControlsSettings(snapshot, controls, false, null, null, 0, {}, {}, { _, _ -> }, { _, _ -> },
                            { _, _, _ -> }, { profile -> titles.value = ParentTitlesState(profile, "Child", loaded = true) }, first, sidebar, scale)
                    })
                focusManager = LocalFocusManager.current
            } }
        }
        try {
            frames(scene, 0)
            repeat(3) { pressDown(scene, focusManager) }
            assertFocus(scene, "Approved and blocked titles")
            activate(scene, focusManager) { titles.value != null }
            assertFocus(scene, "Back to parental controls")
            assertTrue(nodes(scene).map(::text).any { it.contains("For Child") }, "the approved-and-blocked-titles page is the one on screen")
        } finally { scene.close() }
    }

    private fun activate(scene: ImageComposeScene, focusManager: FocusManager?, opened: () -> Boolean) {
        scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyUp))
        frames(scene, 6)
        if (opened()) return
        val action = nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
            ?.config?.getOrNull(SemanticsActions.OnClick)?.action
        assertNotNull(action, "the focused row is activatable")
        action()
        frames(scene, 6)
    }

    private fun pressDown(scene: ImageComposeScene, focusManager: FocusManager?) = press(scene, focusManager, Key.DirectionDown, FocusDirection.Down)

    private fun press(scene: ImageComposeScene, focusManager: FocusManager?, key: Key, direction: FocusDirection) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        if (!consumed) focusManager?.moveFocus(direction)
        frames(scene, 6)
    }

    private fun assertFocus(scene: ImageComposeScene, label: String) {
        frames(scene, 20)
        val focused = nodes(scene).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.map(::text)
        assertTrue(focused.any { it.contains(label) }, "focus is on $label, not $focused")
    }

    private fun frames(scene: ImageComposeScene, start: Int) = repeat(20) { scene.render((start + it) * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private data class TvTitle(val card: Card, val approvable: Boolean = true, val blocked: Boolean = false)

    private fun tvTitlesState(items: List<TvTitle>, blocked: List<BlockedTitle> = emptyList(), notice: String? = null): ParentTitlesState {
        val json = buildJsonObject {
            put("rows", buildJsonArray { add(buildJsonObject {
                put("id", "addon-7"); put("title", "My addon"); put("provider_id", "stremio"); put("addon_id", 7)
                put("items", buildJsonArray {
                    for (item in items) add(buildJsonObject {
                        put("card", Json.encodeToJsonElement(item.card)); put("approval_supported", item.approvable); put("blocked", item.blocked)
                    })
                })
            }) })
            put("complete", true)
        }
        val search = Json { ignoreUnknownKeys = true }.decodeFromJsonElement(ParentTitleSearch.serializer(), json)
        return ParentTitlesState("2", "Child", query = "Season", searched = true, loaded = true, blockedLoaded = true,
            rows = search.rows, notice = notice, blocked = blocked)
    }

    private fun tvSearchState(season: Card, blocked: Boolean, notice: String): ParentTitlesState =
        tvTitlesState(listOf(TvTitle(season, blocked = blocked)),
            if (blocked) listOf(BlockedTitle("tt0409591", "series", "Show")) else emptyList(), notice)

    private fun focused(scene: ImageComposeScene): SemanticsNode? =
        nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }

    private fun focusNextUntil(scene: ImageComposeScene, focusManager: FocusManager?, what: String, condition: () -> Boolean) {
        repeat(30) {
            if (condition()) return
            focusManager?.moveFocus(FocusDirection.Next)
            frames(scene, 6)
        }
        assertTrue(condition(), "focus reaches $what, now ${focused(scene)?.let(::text)}")
    }

    private fun savedTitles(approved: List<String>, blocked: List<String>) = ParentTitlesState("2", "Child", loaded = true, blockedLoaded = true,
        approved = approved.map { ApprovedTitle(it, "movie", it) }, blocked = blocked.map { BlockedTitle(it, "movie", it) })

    private fun onTheTitlesPage(state: () -> ParentTitlesState, blocks: Boolean = true, check: (ImageComposeScene, FocusManager) -> Unit) {
        lateinit var focusManager: FocusManager
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvSettingsFixture(local = false, addons = emptyList(), enabled = emptySet(), busy = false, error = null, notice = null,
                    install = {}, toggle = { _, _ -> }, profiles = {}, leave = {}, profile = PreviewData.profile,
                    initialSection = TvSettingsSection.Parental, parental = { first, _, scale ->
                        val block: ((Card) -> Unit)? = if (blocks) ({ }) else null
                        val unblock: ((BlockedTitle) -> Unit)? = if (blocks) ({ }) else null
                        val refreshBlocked: ((Boolean) -> Unit)? = if (blocks) ({ }) else null
                        ParentTitlesSettings(state(), false, null, {}, {}, {}, { _, _ -> }, {}, block, unblock, refreshBlocked, first,
                            television = true, scale = scale)
                    })
                focusManager = LocalFocusManager.current
            }
        }
        try {
            frames(scene, 0)
            assertFocus(scene, "Back to parental controls")
            check(scene, focusManager)
        } finally { scene.close() }
    }

    private fun assertWholeRing(scene: ImageComposeScene, label: String) {
        val node = assertNotNull(focused(scene), "$label has the remote")
        val box = Rect(node.positionInRoot, node.size.toSize())
        assertEquals(box, node.boundsInRoot, "$label is cut off")
        assertTrue(box.top >= 8f && box.bottom <= Surfaces.tv.height - 8f, "the ring of $label leaves the screen: $box")
    }

    @Test fun tvTheRemoteStaysBetweenTheFirstAndTheLastTitle() {
        val state = savedTitles(List(6) { "Approved ${it + 1}" }, List(6) { "Blocked ${it + 1}" })
        onTheTitlesPage({ state }) { scene, focusManager ->
            assertWholeRing(scene, "the first row")
            repeat(20) { pressDown(scene, focusManager) }
            assertFocus(scene, "Blocked 6")
            assertWholeRing(scene, "the last row")
            repeat(20) { press(scene, focusManager, Key.DirectionUp, FocusDirection.Up) }
            assertFocus(scene, "Back to parental controls")
            assertWholeRing(scene, "the first row")
        }
    }

    @Test fun tvTheRemoteReachesEveryResultWhenNoneCanBeApproved() {
        val names = (1..8).map { "Harbour film $it" }
        val state = tvTitlesState(names.map { TvTitle(Card(MediaIdentity("movie:$it", "movie", emptyList()), provider_id = "addon:7", title = it,
            badges = emptyList()), approvable = false) })
        onTheTitlesPage({ state }, blocks = false) { scene, focusManager ->
            val reached = mutableListOf<String>()
            repeat(20) {
                pressDown(scene, focusManager)
                val action = focused(scene)?.takeIf { text(it) == "Approve title" } ?: return@repeat
                reached += text(nodes(scene).filter { text(it) in names && it.positionInRoot.y < action.positionInRoot.y + action.size.height }
                    .maxBy { it.positionInRoot.y })
            }
            assertEquals(names, reached.distinct())
        }
    }

    @Test fun tvRemovingATitleMovesTheRemoteToItsNeighbour() {
        var state by mutableStateOf(savedTitles(listOf("Harbour", "Orchard", "Lantern"), listOf("Tides", "Orbit")))
        onTheTitlesPage({ state }) { scene, focusManager ->
            focusNextUntil(scene, focusManager, "Orchard") { focused(scene)?.let(::text).orEmpty().contains("Orchard") }
            state = savedTitles(listOf("Harbour", "Lantern"), listOf("Tides", "Orbit"))
            assertFocus(scene, "Lantern")
            focusNextUntil(scene, focusManager, "Orbit") { focused(scene)?.let(::text).orEmpty().contains("Orbit") }
            state = savedTitles(listOf("Harbour", "Lantern"), listOf("Tides"))
            assertFocus(scene, "Tides")
        }
    }

    @Test fun tvBlockedSeasonRowKeepsFocusWhenItsShowIsUnblocked() {
        val season = Card(MediaIdentity("kitsu:11", "series", emptyList()), provider_id = "addon:7", title = "Season", badges = emptyList())
        var state by mutableStateOf(tvSearchState(season, true, "Season is still hidden by another block for Child."))
        val first = FocusRequester()
        var focusManager: FocusManager? = null
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                ParentTitlesSettings(state = state, busy = false, error = null, back = {}, search = {}, refresh = {},
                    approve = { _, _ -> }, revoke = {}, block = {}, unblock = {}, refreshBlocked = {}, first = first, television = true, scale = Surfaces.tv.widthDp / 1920f)
                focusManager = LocalFocusManager.current
            }
        }
        try {
            frames(scene, 0)
            assertTrue(nodes(scene).any { text(it) == "Blocked with its show" })
            assertFalse(nodes(scene).any { text(it) == "Block title" })
            repeat(12) {
                if (nodes(scene).none { it.config.getOrNull(SemanticsProperties.Focused) == true && text(it) == "Approve title" }) {
                    focusManager?.moveFocus(FocusDirection.Next)
                    frames(scene, 6)
                }
            }
            assertFocus(scene, "Approve title")
            state = tvSearchState(season, false, "Season is no longer blocked for Child.")
            frames(scene, 20)
            assertFocus(scene, "Approve title")
            assertTrue(nodes(scene).any { text(it) == "Block title" })
            assertTrue(nodes(scene).any { text(it) == "Season is no longer blocked for Child." })
            repeat(12) {
                if (nodes(scene).none { it.config.getOrNull(SemanticsProperties.Focused) == true && text(it) == "Block title" }) {
                    focusManager?.moveFocus(FocusDirection.Next)
                    frames(scene, 6)
                }
            }
            assertFocus(scene, "Block title")
            state = tvSearchState(season, true, "Season is still hidden by another block for Child.")
            frames(scene, 20)
            assertFocus(scene, "Approve title")
            assertTrue(nodes(scene).any { text(it) == "Blocked with its show" && !it.config.contains(SemanticsActions.OnClick) })
            assertFalse(nodes(scene).any { text(it) == "Block title" })
        } finally { scene.close() }
    }

    @Test fun tvBlockedShowKeepsFocusWhileTheSeasonsTurnBlockedLater() {
        val season1 = Card(MediaIdentity("kitsu:11", "series", emptyList()), provider_id = "addon:7", title = "Season 1", badges = emptyList())
        val season2 = Card(MediaIdentity("kitsu:12", "series", emptyList()), provider_id = "addon:7", title = "Season 2", badges = emptyList())
        val show = Card(MediaIdentity("tt0409591", "series", emptyList()), provider_id = "addon:7", title = "Show", badges = emptyList())
        var state by mutableStateOf(tvTitlesState(listOf(TvTitle(season1), TvTitle(season2), TvTitle(show))))
        val first = FocusRequester()
        var focusManager: FocusManager? = null
        var blocked: Card? = null
        val scene = Surfaces.tv.scene(deterministicImages, heightDp = 1400) {
            Surfaces.tv.Themed {
                ParentTitlesSettings(state = state, busy = false, error = null, back = {}, search = {}, refresh = {},
                    approve = { _, _ -> }, revoke = {}, block = { card ->
                        blocked = card
                        state = tvTitlesState(listOf(TvTitle(season1), TvTitle(season2), TvTitle(show, blocked = true)),
                            listOf(BlockedTitle(show.identity.id, "series", "Show")))
                    }, unblock = {}, refreshBlocked = {}, first = first, television = true, scale = Surfaces.tv.widthDp / 1920f)
                focusManager = LocalFocusManager.current
            }
        }
        try {
            frames(scene, 0)
            val showApproveTop = nodes(scene).filter { text(it) == "Approve title" }.maxOf { it.boundsInRoot.top }
            var lastTop = -1f
            repeat(3) { index ->
                focusNextUntil(scene, focusManager, "Block title ${index + 1}") {
                    val node = focused(scene)
                    node != null && text(node) == "Block title" && node.boundsInRoot.top > lastTop + 1f
                }
                lastTop = focused(scene)!!.boundsInRoot.top
            }
            assertEquals(nodes(scene).filter { text(it) == "Block title" }.maxOf { it.boundsInRoot.top }, lastTop, 1f)
            activate(scene, focusManager) { nodes(scene).any { text(it) == "Block this title?" } }
            pressDown(scene, focusManager)
            assertFocus(scene, "Block")
            activate(scene, focusManager) { blocked != null }
            frames(scene, 20)
            assertEquals(show, blocked)
            val afterBlock = assertNotNull(focused(scene), "focus remains after the show is blocked")
            assertEquals("Approve title", text(afterBlock), "focus lands on the show row's Approve title")
            assertEquals(showApproveTop, afterBlock.boundsInRoot.top, 2f, "the show row keeps the focus")
            state = tvTitlesState(listOf(TvTitle(season1, blocked = true), TvTitle(season2, blocked = true), TvTitle(show, blocked = true)),
                listOf(BlockedTitle(show.identity.id, "series", "Show")))
            frames(scene, 20)
            val afterSeasons = assertNotNull(focused(scene), "focus remains after the seasons answer blocked")
            assertEquals("Approve title", text(afterSeasons))
            assertEquals(showApproveTop, afterSeasons.boundsInRoot.top, 2f, "the seasons answering later do not pull the remote away")
        } finally { scene.close() }
    }

    @Test fun tvBlockingARowWithADisabledApproveMovesFocusToAControl() {
        val first = Card(MediaIdentity("movie:1", "movie", emptyList()), provider_id = "addon:7", title = "First", badges = emptyList())
        val next = Card(MediaIdentity("movie:2", "movie", emptyList()), provider_id = "addon:7", title = "Next", badges = emptyList())
        var state by mutableStateOf(tvTitlesState(listOf(TvTitle(first, approvable = false), TvTitle(next))))
        val initial = FocusRequester()
        var focusManager: FocusManager? = null
        var blocked: Card? = null
        val scene = Surfaces.tv.scene(deterministicImages, heightDp = 1400) {
            Surfaces.tv.Themed {
                ParentTitlesSettings(state = state, busy = false, error = null, back = {}, search = {}, refresh = {},
                    approve = { _, _ -> }, revoke = {}, block = { card ->
                        blocked = card
                        state = tvTitlesState(listOf(TvTitle(first, approvable = false, blocked = true), TvTitle(next)),
                            listOf(BlockedTitle(first.identity.id, "movie", "First")))
                    }, unblock = {}, refreshBlocked = {}, first = initial, television = true, scale = Surfaces.tv.widthDp / 1920f)
                focusManager = LocalFocusManager.current
            }
        }
        try {
            frames(scene, 0)
            val firstBlockTop = nodes(scene).filter { text(it) == "Block title" }.minOf { it.boundsInRoot.top }
            focusNextUntil(scene, focusManager, "the first row's Block title") {
                val node = focused(scene)
                node != null && text(node) == "Block title" && kotlin.math.abs(node.boundsInRoot.top - firstBlockTop) < 1f
            }
            activate(scene, focusManager) { nodes(scene).any { text(it) == "Block this title?" } }
            pressDown(scene, focusManager)
            activate(scene, focusManager) { blocked != null }
            frames(scene, 20)
            val after = assertNotNull(focused(scene), "focus lands on a control when Approve is disabled")
            assertTrue(after.config.contains(SemanticsActions.OnClick), "the focus is on a control")
            assertFalse(after.config.contains(SemanticsProperties.Disabled), "the control is enabled")
        } finally { scene.close() }
    }

    @Test fun tvMovedFocusBeforeTheAnswerStaysOnTheOtherRow() {
        val target = Card(MediaIdentity("movie:1", "movie", emptyList()), provider_id = "addon:7", title = "Target", badges = emptyList())
        val other = Card(MediaIdentity("movie:2", "movie", emptyList()), provider_id = "addon:7", title = "Other", badges = emptyList())
        var state by mutableStateOf(tvTitlesState(listOf(TvTitle(target), TvTitle(other))))
        val initial = FocusRequester()
        var focusManager: FocusManager? = null
        var blocked: Card? = null
        val scene = Surfaces.tv.scene(deterministicImages, heightDp = 1400) {
            Surfaces.tv.Themed {
                ParentTitlesSettings(state = state, busy = false, error = null, back = {}, search = {}, refresh = {},
                    approve = { _, _ -> }, revoke = {}, block = { card -> blocked = card },
                    unblock = {}, refreshBlocked = {}, first = initial, television = true, scale = Surfaces.tv.widthDp / 1920f)
                focusManager = LocalFocusManager.current
            }
        }
        try {
            frames(scene, 0)
            val targetBlockTop = nodes(scene).filter { text(it) == "Block title" }.minOf { it.boundsInRoot.top }
            focusNextUntil(scene, focusManager, "the target row's Block title") {
                val node = focused(scene)
                node != null && text(node) == "Block title" && kotlin.math.abs(node.boundsInRoot.top - targetBlockTop) < 1f
            }
            activate(scene, focusManager) { nodes(scene).any { text(it) == "Block this title?" } }
            pressDown(scene, focusManager)
            activate(scene, focusManager) { blocked != null }
            frames(scene, 20)
            assertEquals(target, blocked)
            focusNextUntil(scene, focusManager, "the other row's Block title") {
                val node = focused(scene)
                node != null && text(node) == "Block title" && node.boundsInRoot.top > targetBlockTop + 1f
            }
            val otherTop = focused(scene)!!.boundsInRoot.top
            state = tvTitlesState(listOf(TvTitle(target, blocked = true), TvTitle(other)),
                listOf(BlockedTitle(target.identity.id, "movie", "Target")))
            frames(scene, 20)
            val after = assertNotNull(focused(scene), "focus stays on the other row")
            assertEquals("Block title", text(after))
            assertEquals(otherTop, after.boundsInRoot.top, 2f, "the answer does not pull focus back to the blocked row")
        } finally { scene.close() }
    }
}
