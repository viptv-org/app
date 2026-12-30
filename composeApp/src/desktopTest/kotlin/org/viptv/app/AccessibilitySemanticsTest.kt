package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.X
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.LocalSelectPresentation
import org.viptv.app.components.PhoneSheet
import org.viptv.app.components.SearchableSelect
import org.viptv.app.components.SelectOption
import org.viptv.app.components.SelectPresentation
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.features.calendar.CalendarDay
import org.viptv.app.features.calendar.TvCalendarScreen
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class)
@RunWith(CaseRunner::class)
class AccessibilitySemanticsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val days = (1..7).map { index ->
        CalendarDay("day-$index", "W", "$index", "Day $index", "Day $index")
    }

    @Test fun everyClickableNodeOnTheMainScreensIsNamedOrHasARole() {
        Shell().use { shell ->
            val violations = buildList {
                for (name in listOf("Home", "Details", "Settings", "Search", "Calendar")) {
                    shell.show(a11yPages.getValue(name))
                    shell.frames()
                    addAll(shell.clickableViolations().map { "$name: $it" })
                }

                // Open the profile menu on Home and walk its overlay items too.
                shell.show(a11yPages.getValue("Home"))
                shell.frames()
                val trigger = shell.nodes().singleOrNull {
                    it.config.contains(SemanticsActions.OnClick) &&
                        it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Profile menu")
                } ?: fail("no profile menu trigger on Home")
                assertTrue(trigger.config[SemanticsActions.OnClick].action!!.invoke(), "the profile trigger opens")
                shell.frames(40)
                addAll(shell.clickableViolations().map { "Profile menu: $it" })
            }
            assertTrue(violations.isEmpty(), "clickable violations:\n${violations.joinToString("\n")}")
        }
    }

    private val pages = a11yPages.keys
    private val surfaces = a11ySurfaces.map { it.name }

    @Test @Each("pages") fun everyClickableOnEveryPageIsNamedOnAPhone(page: String) = everyClickableIsNamed(page, 390, 844)
    @Test @Each("pages") fun everyClickableOnEveryPageIsNamedInAWideWindow(page: String) = everyClickableIsNamed(page, 1280, 900)

    private fun everyClickableIsNamed(page: String, width: Int, height: Int) = Shell(width, height).use { shell ->
        shell.show(a11yPages.getValue(page))
        shell.frames(80)
        assertNamed(shell.unnamedClickables())
    }

    @Test @Each("surfaces") fun everyClickableOnEverySurfaceIsNamed(name: String) {
        val surface = a11ySurfaces.single { it.name == name }
        val scene = surface.surface.scene(deterministicImages) {
            ViptvTheme(surface.television) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) { surface.content() }
            }
        }
        try {
            frames(scene, 80)
            assertNamed(nodes(scene).unnamedClickables(surface.width, surface.height))
        } finally { scene.close() }
    }

    private fun assertNamed(violations: List<String>) =
        assertTrue(violations.isEmpty(), "clickables without a name:\n${violations.joinToString("\n")}")

    @Test fun calendarDateChipsExposeTabRoleAndSelection() {
        Shell().use { shell ->
            shell.show(a11yPages.getValue("Calendar"))
            shell.frames()
            val chips = shell.nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab }
            assertEquals(7, chips.size, "seven date chips, not ${chips.size}")
            assertEquals(1, chips.count { it.config.getOrNull(SemanticsProperties.Selected) == true },
                "exactly one date chip is selected")
        }
    }

    @Test fun tvCalendarDateChipsExposeTabRoleAndSelection() {
        val scene = uiScene(1920, 1080, Density(1f)) {
            ViptvTheme(true) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    TvCalendarScreen(days, emptyList(), {}, {})
                }
            }
        }
        try {
            frames(scene, 40)
            val chips = nodes(scene).filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab }
            assertEquals(7, chips.size, "seven TV date chips, not ${chips.size}")
            assertEquals(1, chips.count { it.config.getOrNull(SemanticsProperties.Selected) == true },
                "exactly one TV date chip is selected")
        } finally { scene.close() }
    }

    @Test fun theSheetCloseButtonsExposeA48dpButtonRole() {
        var closed = false
        val phone = uiScene(390, 844, Density(1f)) {
            ViptvTheme(false) { PhoneSheet(visible = true, title = "Seasons", dismiss = { closed = true }, touch = true) { Text("content") } }
        }
        try {
            frames(phone, 40)
            val close = closeButtons(phone).singleOrNull() ?: fail("no phone sheet close button")
            assertCloseTarget(close)
        } finally { phone.close() }

        val open = mutableStateOf(true)
        val select = uiScene(390, 844, Density(1f)) {
            ViptvTheme(false) {
                CompositionLocalProvider(LocalSelectPresentation provides SelectPresentation.Sheet) {
                    SearchableSelect("Type", listOf(SelectOption("series", "TV")), listOf("series"), {}, open = open)
                }
            }
        }
        try {
            frames(select, 40)
            val close = closeButtons(select).singleOrNull() ?: fail("no select sheet close button")
            assertCloseTarget(close)
        } finally { select.close() }
    }

    @Test fun theSharedIconButtonCarriesItsLabelAndRole() {
        val scene = uiScene(390, 844, Density(1f)) {
            ViptvTheme(false) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    AccessibleIconButton(Lucide.X, "Clear text", {})
                }
            }
        }
        try {
            frames(scene)
            val button = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
                .single { it.config.contains(SemanticsActions.OnClick) }
            assertEquals(Role.Button, button.config.getOrNull(SemanticsProperties.Role))
            assertEquals(listOf("Clear text"), button.config.getOrNull(SemanticsProperties.ContentDescription))
            assertTrue(button.boundsInRoot.width >= 48f && button.boundsInRoot.height >= 48f, "48dp target: ${button.boundsInRoot}")
        } finally { scene.close() }
    }

    @Test fun overlaysExposeTheirPaneTitle() {
        var closed = false
        val phone = uiScene(390, 844, Density(1f)) {
            ViptvTheme(false) { PhoneSheet(visible = true, title = "Seasons", dismiss = { closed = true }, touch = true) { Text("content") } }
        }
        try {
            frames(phone, 40)
            assertTrue(nodes(phone).any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Seasons" },
                "the phone sheet announces its pane")
        } finally { phone.close() }

        val open = mutableStateOf(true)
        val select = uiScene(390, 844, Density(1f)) {
            ViptvTheme(false) {
                CompositionLocalProvider(LocalSelectPresentation provides SelectPresentation.Sheet) {
                    SearchableSelect("Type", listOf(SelectOption("series", "TV")), listOf("series"), {}, open = open)
                }
            }
        }
        try {
            frames(select, 40)
            assertTrue(nodes(select).any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Type" },
                "the select sheet announces its pane")
        } finally { select.close() }
    }

    @Test fun theProfileTriggerIsAButtonAndItsMenuAnnouncesAPane() {
        Shell().use { shell ->
            shell.show(a11yPages.getValue("Home"))
            shell.frames()
            val trigger = shell.nodes().single {
                it.config.contains(SemanticsActions.OnClick) &&
                    it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Profile menu")
            }
            assertEquals(Role.Button, trigger.config.getOrNull(SemanticsProperties.Role), "the trigger is Role.Button")
            assertTrue(trigger.config[SemanticsActions.OnClick].action!!.invoke(), "the trigger opens")
            shell.frames(40)
            assertTrue(shell.nodes().any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Profile menu" },
                "the profile menu announces its pane")
        }
    }

    private fun assertCloseTarget(node: SemanticsNode) {
        assertEquals(Role.Button, node.config.getOrNull(SemanticsProperties.Role), "the close button is Role.Button")
        assertEquals(listOf("Close"), node.config.getOrNull(SemanticsProperties.ContentDescription), "the close button reads Close")
        assertTrue(node.boundsInRoot.width >= 48f && node.boundsInRoot.height >= 48f,
            "the close button is a 48dp target: ${node.boundsInRoot}")
    }

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun closeButtons(scene: ImageComposeScene) = nodes(scene)
        .filter { it.config.contains(SemanticsActions.OnClick) &&
            it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { c -> c == "Close" } }

    private class Shell(private val width: Int = 390, private val height: Int = 844) : AutoCloseable {
        private val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val controller = ApplicationController(scope, store)
        private var previousLoader: ImageLoader? = null
        private var appLoader: ImageLoader? = null
        private var frame = 0L
        val scene = uiScene(width, height, Density(1f)) {
            val context = LocalPlatformContext.current
            remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
            App(providedController = controller, manageControllerLifecycle = false)
            appLoader = SingletonImageLoader.get(context)
        }

        fun show(state: ApplicationState) {
            controller.mutable.value = state
            frame = 0
        }

        fun frames(count: Int = 20) = repeat(count) { scene.renderSettlingFrame(frame++ * 16_666_667L, it, count) }

        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }

        fun unnamedClickables(): List<String> = nodes().unnamedClickables(width, height)

        fun clickableViolations(): List<String> = nodes()
            .filter { it.config.contains(SemanticsActions.OnClick) }
            .flatMap { node ->
                val description = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                val text = node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                val role = node.config.getOrNull(SemanticsProperties.Role)
                val where = node.boundsInRoot.toString()
                val placed = node.boundsInRoot.width > 0f && node.boundsInRoot.height > 0f
                buildList {
                    if (description.isEmpty() && text.isEmpty() && role == null) add("$where: no label or role")
                    if (node.config.contains(SemanticsActions.SetText)) return@buildList
                    if (description.isNotEmpty() && text.isEmpty()) {
                        if (role == null) add("$where: '$description' has no role")
                        val onRail = generateSequence(node.parent) { it.parent }.any {
                            it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)?.maxValue?.invoke()?.let { end -> end > 0f } == true
                        }
                        val targetWidth = if (onRail) node.size.width.toFloat() else node.boundsInRoot.width
                        if (placed && (targetWidth < 44f || node.boundsInRoot.height < 44f))
                            add("$where: '$description' is under 44dp")
                    }
                }
            }

        override fun close() {
            scene.close(); scope.cancel()
            appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
    }

    private var frame = 0L
    private fun frames(scene: ImageComposeScene, count: Int = 20) =
        repeat(count) { scene.renderSettlingFrame(frame++ * 16_666_667L, it, count) }

    private companion object {
        fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    }
}
