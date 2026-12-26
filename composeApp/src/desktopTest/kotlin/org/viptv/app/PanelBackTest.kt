package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.viptv.app.cast.*
import org.viptv.app.components.*
import org.viptv.app.connection.*
import org.viptv.app.downloads.DownloadState
import org.viptv.app.features.details.BrowserDetailsDialog
import org.viptv.app.features.downloads.*
import org.viptv.app.features.entry.*
import org.viptv.app.features.home.*
import org.viptv.app.features.live.*
import org.viptv.app.features.player.*
import org.viptv.app.features.remote.*
import org.viptv.app.features.settings.*
import org.viptv.app.features.sources.*
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.PlaybackTracks
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.app.updates.UpdateNotice
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import org.viptv.engine.wire.VizioControllerOutput
import org.viptv.engine.wire.VizioControllerOutputKind
import kotlin.test.*

private const val REPORTED_FAILURES = 3

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(180)
class PanelBackTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Step(val name: String, val open: suspend Page.() -> Unit = {}, val shown: Page.() -> Boolean)
    private class Panel(val name: String, val steps: List<Step>, val television: Boolean = false, val pointer: Boolean = false,
        val content: @Composable Page.() -> Unit)

    private enum class Press { Swipe, KeyWithNothingFocused, Key }

    private fun phone(name: String, content: @Composable Page.() -> Unit) =
        Panel(name, listOf(Step(name) { open })) { content() }
    private fun tv(name: String, content: @Composable Page.() -> Unit) =
        Panel(name, listOf(Step(name) { open }), television = true) { content() }

    private val source = SourceCandidate("one", "addon:1", "Fixture 1080p", detail = "Fixture release", quality_height = 1080,
        presentation = SourcePresentation(provider_name = "Fixture", source_id = "Fixture"))
    private val options = (1..6).map { SelectOption("lang-$it", "Language $it") }
    private val movie = FakeDownloads.movie()
    private val episodes = (1L..3L).map { FakeDownloads.episode(1, it, series = "tt-series:$it") }
    private val saved = FakeDownloads.item(movie, DownloadState.Completed)
    private val downloads = FakeDownloads(listOf(saved)).actions()
    private val livingRoom = VizioTv("Living Room", "https://192.168.1.20:7345")
    private val bedroom = VizioTv("Bedroom", "https://192.168.1.21:7345")
    private val devices = AccountDevices(AccountIdentity("1", "viewer", "Viewer", "member"),
        listOf(AccountDevice("tv", "This TV", "device", 1791982800, current = true, can_sign_out = false, client = "android-tv/1.42.0", can_rename = true)),
        can_sign_out_all = true, can_sign_out_others = true)

    private class Remote : VizioRemoteEngine {
        override suspend fun run(operation: String, input: JsonObject) =
            VizioControllerOutput(VizioControllerOutputKind.COMPLETE, null, null, null, null, false)
        override fun close() = Unit
    }
    private class Host : CastHost {
        override val profileId = "1"
        override val server = null
        override val senderName = "Phone"
        override suspend fun admit(target: CastTarget, source: SourceCandidate, client: JsonObject, positionMillis: Long?, defaultReceiver: Boolean) = awaitCancellation()
        override suspend fun channelSource(target: CastTarget): SourceCandidate? = null
        override fun chooseSource(target: CastTarget) = Unit
        override fun playHere(target: CastTarget, positionMillis: Long?) = Unit
        override fun started(target: CastTarget) = Unit
        override fun refusal(error: Exception): String? = null
    }

    private fun remote(name: String, vararg steps: Step) = Panel(name, listOf(Step("the remote") { open && has("Vizio TV") }) + steps) {
        if (open) TvRemoteOverlay(livingRoom, "https://example.invalid/tv/", false, {}, scope, dismiss, devices = listOf(livingRoom, bedroom)) { Remote() }
    }

    private fun cast(sheet: String) = Panel("Cast, $sheet", listOf(Step(sheet, { click(sheet) }) { described("Close").size == 2 })) {
        val live = CastTarget(Card(MediaIdentity("news", "channel", emptyList()), provider_id = "fixture", title = "News", badges = emptyList()), channelId = "news")
        CastExpandedController(CastSession(CastDevice("Living Room TV"), live, CastPhase.Playing), remember { CastController(scope, Host()) }, {}, null)
    }

    private fun select(presentation: SelectPresentation) = Panel("Select, $presentation", listOf(Step("the options") { open }),
        television = presentation == SelectPresentation.Panel) {
        val expanded = remember { mutableStateOf(true) }
        val closed = !expanded.value
        SideEffect { if (closed && open) dismiss() }
        CompositionLocalProvider(LocalSelectPresentation provides presentation) {
            SearchableSelect("Audio language", options, emptyList(), {}, open = expanded)
        }
    }

    @Composable private fun Page.TitleMenu(television: Boolean) = CardMenu(movie, saved = false, removal = null,
        actions = CardActions(play = {}, toggleSave = {}, isSaved = { false }), onDismiss = dismiss, onPlay = {}, onInfo = {}, onToggleSave = {},
        television = television)

    private val inPage = listOf(
        phone("Source details, phone") { if (open) SourceDetailsPanel(source, false, 1f, dismiss) },
        tv("Source details, TV") { if (open) SourceDetailsPanel(source, true, 1f, dismiss) },
        Panel("Source details over the sources", listOf(Step("Source details", {
            click(SOURCE_MENU_TARGET_LABEL); click(SOURCE_DETAILS_LABEL)
        }) { pane(SOURCE_DETAILS_LABEL) }), pointer = true) {
            SourcesScreen(null, listOf(source), false, null, {}, {})
        },
        Panel("Download details over Downloads", listOf(Step("Download details", { click { it.contains("Arrival") } }) { has(DOWNLOAD_DETAILS_TITLE) })) {
            CompositionLocalProvider(LocalDownloadActions provides downloads, LocalDownloadIndex provides rememberDownloadIndex(downloads)) {
                DownloadsScreen(downloads, offline = false, browse = {}, showTitle = false)
            }
        },
        phone("Live organizer, phone") {
            if (open) LiveOrganizeScreen(LiveOrganizeState(loaded = true), dismiss, {}, {}, { _, _, _ -> }, { _, _ -> }, { _, _, _, _ -> },
                { _, _, _ -> }, { _, _, _ -> }, { _, _ -> }, {}, {}, {}, {}, {}, { _, _ -> })
        },
        tv("Live organizer, TV") {
            if (open) TvLiveOrganizeScreen(LiveOrganizeState(loaded = true), dismiss, {}, {}, { _, _, _ -> }, { _, _ -> },
                { _, _, _ -> }, { _, _, _ -> }, {}, {}, {}, {})
        },
        remote("TV remote, More", Step("More", { click("More") }) { has("Done") }),
        remote("TV remote, inputs", Step("the inputs", { click("Input") }) { described("Close").isNotEmpty() }),
        remote("TV remote, devices", Step("the devices", { click("Living Room") }) { has("Paired devices") }),
        remote("TV remote, device details",
            Step("the device", { click("Living Room"); click("About Bedroom") }) { has("Forget") }),
        cast("Audio & subtitles"), cast("Channels"),
        tv("Add-on address, TV") { if (open) TvAddonEntryPage("", {}, false, null, 1f, true, dismiss, {}) },
        tv("VOD match form, TV") {
            TvSettingsFixture(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, PreviewData.profile,
                initialSection = TvSettingsSection.VodMatches, vodMatches = { first, sidebar, scale ->
                    TvVodMatchesSettings(VodMatchesState(providers = listOf(VodMatchProvider(1, "Fixture")),
                        rows = listOf(VodMatchRow("vod:1", 1, "movie", "Arrival", 2016)), loaded = true,
                        form = VodMatchForm("vod:1", "movie", "Arrival", "Fixture").takeIf { open }),
                        scale, first, sidebar, {}, {}, {}, {}, {}, {}, dismiss, {}, {})
                })
        },
        Panel("Devices, TV", listOf(
            Step("the devices", { click("Devices & sessions") }) { has("No other devices are signed in.") },
            Step("a device's actions", { click { it.contains("This TV") } }) { has("Rename") }), television = true) {
            TvSettingsFixture(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, null,
                initialSection = TvSettingsSection.Account, account = TvAccountInfo("Viewer", "viewer", "member"), accountRequested = {},
                tvDevices = { first, sidebar, scale, back -> TvAccountDevices(devices, false, null, {}, scale, first, sidebar, back) })
        },
        phone("Profile setup, avatar") {
            if (open) ProfileSetupScreen(ProfileSetup(ProfileSetupPurpose.FirstProfile, "Sam", ProfileSetupStep.Avatar), false, null,
                AvatarPickerLayout.Phone, ProfileSetupActions({}, {}, {}, {}, dismiss))
        },
    )

    private val windows = listOf(
        phone("Popover menu") { PopoverMenu(open, dismiss, paneTitle = "Genres") { Text("Comedy") } },
        tv("Popover menu, TV") { PopoverMenu(open, dismiss, paneTitle = "Genres", television = true) { Text("Comedy") } },
        phone("Title menu") {
            if (open) InputPopup(dismiss) { TitleMenu(television = false) }
        },
        tv("Title menu, TV") {
            if (open) InputPopup(dismiss) { TitleMenu(television = true) }
        },
        phone("Sheet") { PhoneSheet(open, "Seasons", dismiss, touch = true) { Text("Season 1") } },
        select(SelectPresentation.Popover), select(SelectPresentation.Sheet), select(SelectPresentation.Panel),
        phone("Dropdown menu") { Box { InputMenu(open, dismiss) { Text("Season 1") } } },
        phone("Popup") { if (open) InputPopup(dismiss) { Text("Up next") } },
        phone("Dialog") { if (open) InputDialog(dismiss) { Text("Leave?") } },
        phone("Alert dialog") { if (open) InputAlertDialog(dismiss, { Text("OK") }, title = { Text("Remove?") }) },
        tv("TV dialog panel") { if (open) TvNoticeDialog(1f, "Notice", "Fixture", onDismiss = dismiss) },
        tv("Update notice, TV") { if (open) UpdateNotice("Update available", "Fixture", "Update", "Later", {}, dismiss, true) },
        phone("Avatar picker") { if (open) AvatarPicker(PreviewData.profile, false, AvatarPickerLayout.Phone, dismiss, { _, _ -> }) },
        phone("Track picker") {
            if (open) PlaybackTrackPicker(PlaybackTracks(), {}, dismiss, true, ProfilePreferences(), {}, "#BF000000", WindowInsets(0, 0, 0, 0))
        },
        phone("Episode picker, phone") { if (open) PhoneEpisodePicker(episodes[1], episodes, {}, dismiss, WindowInsets(0, 0, 0, 0)) },
        tv("Episode picker, TV") { if (open) TvPlayerEpisodePicker(episodes, 1f, episodes[1], {}, dismiss) },
        Panel("Details dialog", listOf(Step("Details") { open }), pointer = true) {
            if (open) BrowserDetailsDialog(PreviewData.detail, false, null, dismiss, {})
        },
        Panel("Source details over the browser's source drawer", listOf(Step("the drawer") { open },
            Step("Source details", { click(SOURCE_MENU_TARGET_LABEL); click(SOURCE_DETAILS_LABEL) }) { pane(SOURCE_DETAILS_LABEL) }), pointer = true) {
            if (open) BrowserSourceDrawer(dismiss) { SourcesScreen(null, listOf(source), false, null, {}, dismiss) }
        },
        Panel("Source details over the TV sources", listOf(Step("the sources") { open },
            Step("Source details", { holdOk { has(SOURCE_DETAILS_LABEL) }; click(SOURCE_DETAILS_LABEL) }) { pane(SOURCE_DETAILS_LABEL) }), television = true) {
            if (open) TvSourcesScreen(null, listOf(source), false, null, {}, dismiss, info = emptyMap())
        },
        Panel("A menu inside a sheet", listOf(Step("the sheet") { open }, Step("the menu", { click("Sort") }) { has("Newest") })) {
            PhoneSheet(open, "Filters", dismiss, touch = true) {
                var menu by remember { mutableStateOf(false) }
                Box {
                    Text("Sort", Modifier.pointerClickable { menu = true })
                    InputMenu(menu, { menu = false }) { Text("Newest") }
                }
            }
        },
    )

    @Test fun aBackSwipeClosesEachOpenPanelBeforeThePage() = backClosesTopmostFirst(inPage, Press.Swipe)
    @Test fun aBackKeyClosesEachOpenPanelBeforeThePage() = backClosesTopmostFirst(inPage, Press.Key)
    @Test fun aBackKeyWithNothingFocusedClosesEachOpenPanelBeforeThePage() = backClosesTopmostFirst(inPage, Press.KeyWithNothingFocused)
    @Test fun aBackSwipeClosesEachOpenWindowBeforeThePage() = backClosesTopmostFirst(windows, Press.Swipe)
    @Test fun aBackKeyClosesEachOpenWindowBeforeThePage() = backClosesTopmostFirst(windows, Press.Key)
    @Test fun aBackKeyWithNothingFocusedClosesEachOpenWindowBeforeThePage() = backClosesTopmostFirst(windows, Press.KeyWithNothingFocused)

    private fun backClosesTopmostFirst(panels: List<Panel>, press: Press) {
        val failures = mutableListOf<String>()
        runBlocking { loadAvatarCatalog(); for (panel in panels) {
            if (failures.size == REPORTED_FAILURES) break
            runCatching {
                Page(panel).use { page ->
                    panel.steps.forEach { step -> step.open(page); page.await("${step.name} to open") { step.shown(page) } }
                    panel.steps.indices.reversed().forEach { index ->
                        page.press(press)
                        page.await("${panel.steps[index].name} to close") { !panel.steps[index].shown(page) }
                        panel.steps.take(index).forEach { assertTrue(it.shown(page), "Back also closed ${it.name}") }
                        assertEquals(0, page.pageBacks, "Back also reached the page behind ${panel.steps[index].name}")
                        assertTrue(page.closes <= 1, "one Back closed it ${page.closes} times")
                    }
                    page.press(press)
                    assertEquals(1, page.pageBacks, "with nothing open, Back goes to the page")
                }
            }.onFailure { failures += "${panel.name}: ${it.message}" }
        } }
        assertTrue(failures.isEmpty(), "$press:\n${failures.joinToString("\n")}")
    }

    private class Page(panel: Panel) : AutoCloseable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var open by mutableStateOf(true)
        var closes = 0
        var pageBacks = 0
        val dismiss: () -> Unit = { closes++; open = false }
        private val system = DirectNavigationEventInput()
        private val edge = EdgeSwipe()
        private var focus: FocusManager? = null
        private var frame = 0L
        private val scene = uiScene(if (panel.television) 1920 else 390, if (panel.television) 1080 else 844, Density(1f)) {
            SystemBackInput(system)
            SystemBackInput(edge)
            NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), onBackCompleted = { pageBacks++ })
            focus = LocalFocusManager.current
            ViptvTheme(panel.television, pointer = panel.pointer) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) { panel.content(this@Page) }
            }
        }.also { scene -> repeat(30) { scene.renderSettlingFrame(frame++ * FRAME_NANOS, it, 30) } }

        fun press(press: Press) {
            if (press != Press.Key) { focus!!.clearFocus(force = true); frames(2) }
            when (press) {
                Press.Swipe -> edge.swipe { frames(1) }
                else -> {
                    val taken = scene.sendKeyEvent(KeyEvent(Key.Back, KeyEventType.KeyDown))
                    scene.sendKeyEvent(KeyEvent(Key.Back, KeyEventType.KeyUp))
                    if (!taken) system.backCompleted()
                }
            }
            frames(30)
        }

        private fun frames(count: Int) = repeat(count) { scene.renderSettlingFrame(frame++ * FRAME_NANOS, it, count) }
        suspend fun await(what: String, condition: () -> Boolean) { if (!condition()) frame = scene.awaitRender(from = frame, what = what, condition = condition) }
        private fun nodes() = scene.semanticsNodes()
        private fun labels(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        fun has(text: String) = nodes().any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
        fun described(label: String) = nodes().filter { label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        fun pane(title: String) = nodes().any { it.config.getOrNull(SemanticsProperties.PaneTitle) == title }
        fun click(name: String) = click { it == name }
        fun click(match: (String) -> Boolean) {
            frame = scene.clickWhenReady("a control among ${nodes().flatMap(::labels).distinct()}", from = frame) {
                nodes().lastOrNull { it.config.contains(SemanticsActions.OnClick) && labels(it).any(match) }
            }
            frames(30)
        }
        suspend fun holdOk(until: () -> Boolean) {
            scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
            await("the held row's menu", until)
            scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
            frames(30)
        }
        override fun close() { scene.close(); scope.cancel() }
    }
}
