package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.viptv.app.cast.*
import org.viptv.app.connection.*
import org.viptv.app.crash.CrashReport
import org.viptv.app.features.remote.VizioRemoteEngine
import org.viptv.app.features.settings.DeviceRecordStore
import org.viptv.app.features.settings.LocalWatchOnTv
import org.viptv.app.features.settings.VizioTv
import org.viptv.app.features.settings.WatchOnTvState
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import org.viptv.app.updates.AppUpdater
import org.viptv.app.updates.AppWithUpdates
import org.viptv.app.updates.InstallResult
import org.viptv.app.updates.UpdateFeeds
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class ScreenCoverTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class Layout(val width: Int, val height: Int) {
        Phone(390, 844), Tablet(1280, 800), Browser(1440, 900), Desktop(1440, 900), Tv(1920, 1080)
    }

    private val channels = (1..12).map { number ->
        LiveChannel("ch-$number", "m3u:1", Card(MediaIdentity("ch-$number", "live", emptyList()), provider_id = "m3u:1",
            title = "Fixture News $number", badges = emptyList()))
    }
    private val livePage = LivePage(channels = channels, groups = emptyList(), complete = true, availability = Availability.AVAILABLE,
        connections = listOf(IntegrationConnection("m3u:1", "m3u", "7", name = "IPTV", enabled = true, revision = 1, capabilities = emptyList())))
    private val live = ApplicationState(screen = Screen.Live, selectedProfile = "2", profiles = PreviewData.profiles, home = PreviewData.home,
        accountAccess = AccountAccess("owner", true), livePage = livePage, preferences = PreferencesSnapshot(preferences = ProfilePreferences()))
    private fun film(number: Int) = Card(MediaIdentity("film-$number", "movie", emptyList()), provider_id = "fixture", title = "Fixture Film $number",
        badges = emptyList())
    private fun home(first: Int) = HomeSnapshot(Scope("server", "owner", "2", 1), 1, hero = film(first), featured = listOf(film(first)),
        rows = listOf(first, first + 10).map { from -> HomeRow(id = "row-$from", title = "Row $from", provider_id = "addon:1", state = RowState.READY,
            cards = (from..from + 5).map(::film)) }, complete = true)
    private val tvHome = live.copy(screen = Screen.Home, home = home(1))
    private val livingRoom = VizioTv("Living Room", "https://192.168.1.20:7345", "V4K55X-0804")

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private object NoRemote : VizioRemoteEngine {
        override suspend fun run(operation: String, input: JsonObject) =
            VizioControllerOutput(VizioControllerOutputKind.COMPLETE, null, null, null, null, false)
        override fun close() = Unit
    }

    private class ConnectedSender : CastSender {
        override val link = MutableStateFlow<CastLink>(CastLink.Connected(CastDevice("Living Room TV")))
        override val events = MutableSharedFlow<CastEvent>()
        override fun choose() {}
        override suspend fun load(load: CastLoad) {}
        override fun send(message: JsonObject) {}
        override fun play() {}
        override fun pause() {}
        override fun seek(positionMillis: Long) {}
        override fun volume(level: Float) {}
        override fun mute(muted: Boolean) {}
        override fun tracks(active: List<Long>) {}
        override fun unload() {}
        override fun end() {}
        override fun leave() {}
        override fun reconnect() {}
    }

    private class Keyboard : SoftwareKeyboardController, PlatformTextInputInterceptor {
        var sessions = 0
        override fun show() {}
        override fun hide() {}
        override suspend fun interceptStartInputMethod(request: PlatformTextInputMethodRequest, nextHandler: PlatformTextInputSession): Nothing {
            sessions++
            try { awaitCancellation() } finally { sessions-- }
        }
    }

    private inner class Page(val layout: Layout, private val titleBar: Boolean = false, start: ApplicationState = live,
        content: @Composable (Page) -> Unit) : AutoCloseable {
        val clock = ControllerClock()
        private val remote = RemoteConnection("https://watch.example", NoSession,
            clock.server { respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json")) }, browserMode = false)
        val controller = ApplicationController(clock.scope, NoSession).also { it.connection = remote; it.mutable.value = start }
        val updates = FakeUpdatePlatform(feedJson(1301)).apply { verified += 1301 }
        val updater = AppUpdater(updates, clock.scope) { UpdateFeeds("https://viptv.example/updates/android/update.json") }
        val keyboard = Keyboard()
        var promptAllowed by mutableStateOf(false)
        lateinit var focus: FocusManager
        private var frame = 0L
        private val scene = uiScene(layout.width / 2, layout.height / 2, Density(.5f)) {
            focus = LocalFocusManager.current
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                InterceptPlatformTextInput(keyboard) { content(this@Page) }
            }
        }

        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun texts() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
        fun described(name: String) = nodes().any { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        fun until(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(from = frame, what = "$layout: $what") { clock.settle(); condition() }
        }
        fun settle() = repeat(SETTLE_FRAMES) { clock.settle(); scene.renderFrame(frame++ * FRAME_NANOS) }

        private fun fields() = nodes().filter { it.config.contains(SemanticsActions.SetText) }
        private fun SemanticsNode.hasFocus() = config.getOrNull(SemanticsProperties.Focused) == true
        fun field(): SemanticsNode? = fields().let { if (titleBar) it.firstOrNull() else it.lastOrNull() }
        fun otherFieldFocused() = field()?.id.let { page -> fields().any { it.id != page && it.hasFocus() } }
        private fun edit() = checkNotNull(field()) { "$layout: the page has no field: ${texts()}" }.config
        val text get() = edit()[SemanticsProperties.EditableText].text
        val focused get() = field()?.hasFocus() == true
        fun focusField() = checkNotNull(edit()[SemanticsActions.RequestFocus].action)()
        fun focusTitleBarField() = checkNotNull(fields().first().config[SemanticsActions.RequestFocus].action)()
        fun clickField() = checkNotNull(edit()[SemanticsActions.OnClick].action)()
        fun pickField(what: String) = until(what) { if (!focused) focusField(); focused && keyboard.sessions == 1 }
        fun type(value: String) = checkNotNull(edit()[SemanticsActions.SetText].action)(AnnotatedString(value))

        fun holdingFocus(): List<String> = nodes().filter { it.hasFocus() }.map { node ->
            (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")
        }
        fun holds(name: String) = holdingFocus().any { name in it }
        fun press(key: Key) {
            val taken = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            val direction = mapOf(Key.DirectionUp to FocusDirection.Up, Key.DirectionDown to FocusDirection.Down,
                Key.DirectionLeft to FocusDirection.Left, Key.DirectionRight to FocusDirection.Right,
                Key.Tab to FocusDirection.Next)[key]
            if (!taken && direction != null) focus.moveFocus(direction)
            settle()
        }
        fun walk(key: Key, to: String) {
            repeat(MOST_PRESSES) { if (holds(to)) return; press(key) }
            fail("$layout: $key never reached $to, focus: ${holdingFocus()}, page: ${texts()}")
        }

        fun update() { updater.install(); clock.settle() }
        fun cast() { assertTrue(controller.cast.cast(CastTarget(channels.first().card, channelId = "ch-1"))) }

        override fun close() {
            scene.close()
            controller.releaseRemotePlayback()
            clock.close()
            remote.close()
        }
    }

    private fun Page.covered(cover: String, raise: () -> Unit, lower: () -> Unit, titleBarInUse: Boolean = false, shown: () -> Boolean) = use {
        fun assertBehind(what: String) {
            assertFalse(focused, what)
            assertEquals(if (titleBarInUse && otherFieldFocused()) 1 else 0, keyboard.sessions, what)
        }
        until("the page's field") { field() != null }
        pickField("the field's keyboard")
        type("kept")
        until("the typed text") { text == "kept" }

        raise()
        until(cover) { shown() }
        settle()
        assertBehind("$layout: $cover takes the field's focus and closes its keyboard")

        focusField(); settle()
        assertBehind("$layout: a focus request behind $cover")
        clickField(); settle()
        assertBehind("$layout: a click behind $cover")
        for (direction in listOf(FocusDirection.Enter, FocusDirection.Next, FocusDirection.Previous, FocusDirection.Up, FocusDirection.Down,
            FocusDirection.Left, FocusDirection.Right)) repeat(3) {
            focus.moveFocus(direction); settle()
            assertBehind("$layout: $direction behind $cover")
        }

        lower()
        until("the page without $cover") { !shown() }
        settle()
        assertEquals("kept", text, "$layout: the field keeps its text after $cover")
        val touch = layout == Layout.Phone || layout == Layout.Tablet
        if (touch) assertBehind("$layout: the keyboard stays closed after $cover")
        else if (layout != Layout.Browser && !titleBarInUse) assertTrue(focused, "$layout: the field has its focus back after $cover: ${holdingFocus()}")
        pickField("the field's keyboard after $cover")
        assertEquals("kept", text)
    }

    @Composable private fun LiveApp(layout: Layout, controller: ApplicationController) = App(television = layout == Layout.Tv,
        browser = layout == Layout.Browser, providedController = controller, manageControllerLifecycle = false)

    @Composable private fun LiveDesktop(controller: ApplicationController) = DesktopShell(controller, GlobalBack(controller), mac = false,
        controls = DesktopWindowControls(minimize = {}, maximize = {}, close = {}), manageControllerLifecycle = false,
        remoteEngineFactory = { NoRemote })

    private fun updating(layout: Layout, titleBar: Boolean = false, content: @Composable (ApplicationController) -> Unit) =
        Page(layout, titleBar) { page -> AppWithUpdates(page.updater, layout == Layout.Tv, promptAllowed = false) { content(page.controller) } }.also {
            it.updater.foreground(playing = false)
            it.clock.settle()
        }

    private class Start(val name: String, val state: ApplicationState, val reach: Page.() -> Unit)

    private val homeCard = Start("Fixture Film 12", tvHome) {
        until("Home") { "Row 1" in texts() }
        walk(Key.DirectionDown, "Fixture Film 11")
        press(Key.DirectionRight)
    }
    private val homeCardWithACrashCard = Start(homeCard.name, tvHome.copy(pendingCrashReport = CrashReport()), homeCard.reach)
    private val topBarTab = Start("Movies", tvHome) {
        until("Home") { "Row 1" in texts() }
        walk(Key.DirectionUp, "Home")
        walk(Key.DirectionRight, "Movies")
    }
    private val settingsRow = Start("Privacy", live.copy(screen = Screen.Settings, settingsEntrySection = "About")) {
        until("Settings") { holds("Version") }
        walk(Key.DirectionDown, "Privacy")
    }
    private val guideChannel = Start("Fixture News 3", live) {
        until("Live") { described("1, Fixture News 1") || holdingFocus().isNotEmpty() }
        walk(Key.DirectionDown, "Fixture News 3")
    }

    private enum class WayOut { Later, Skip, CancelledInstall }

    private fun Page.updateFromThePrompt(way: WayOut) {
        updates.installAllowed = way != WayOut.Later
        updates.relaunchesAfterUpdate = way != WayOut.Skip
        updates.reopenScreen = way == WayOut.Skip
        val gate = CompletableDeferred<Unit>().also { updates.installGate = it }
        promptAllowed = true
        until("the update prompt") { holds("Install") }
        press(Key.Enter)
        until("the Updating screen") { updatingShown }
        if (way != WayOut.CancelledInstall) {
            val leave = way.name
            until("the step's buttons") { holds("Open settings") }
            walk(Key.DirectionRight, leave)
            press(Key.Enter)
        }
        promptAllowed = false
        if (way != WayOut.Later) {
            until("the install") { updates.installResult != null }
            updates.installResult!!(InstallResult.Cancelled)
            gate.complete(Unit)
        }
        until("the page without the Updating screen") { !updatingShown }
        settle()
    }

    private fun tvRemote(start: Start, check: Page.() -> Unit) = Page(Layout.Tv, start = start.state) { page ->
        AppWithUpdates(page.updater, television = true, promptAllowed = page.promptAllowed) { LiveApp(Layout.Tv, page.controller) }
    }.use { page ->
        page.updater.foreground(playing = false)
        page.clock.settle()
        start.reach(page)
        page.until(start.name) { page.holds(start.name) }
        page.check()
    }

    private fun updatingLayouts() = listOf(
        updating(Layout.Phone) { LiveApp(Layout.Phone, it) },
        updating(Layout.Tv) { LiveApp(Layout.Tv, it) },
        updating(Layout.Desktop) { LiveDesktop(it) },
        updating(Layout.Desktop, titleBar = true) { LiveDesktop(it) },
    )

    private val Page.updatingShown get() = nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == "app-updating" }

    @Test fun theUpdatingScreenClosesTheKeyboardWhileItInstalls() {
        for (page in updatingLayouts()) {
            val gate = CompletableDeferred<Unit>()
            page.updates.installGate = gate
            page.covered("the Updating screen", raise = page::update,
                lower = { page.updates.installResult!!(InstallResult.Cancelled); gate.complete(Unit); page.clock.settle() }) { page.updatingShown }
        }
    }

    @Test fun theUpdatingScreenClosesTheKeyboardWhileItAsksForPermission() {
        for (page in updatingLayouts()) {
            page.updates.installAllowed = false
            page.covered("the Updating screen's permission step", raise = page::update,
                lower = { page.updater.dismissPendingInstall(); page.clock.settle() }) { page.updatingShown && "Allow updates" in page.texts() }
        }
    }

    @Test fun theExpandedCastControllerClosesTheKeyboard() {
        for (layout in listOf(Layout.Phone, Layout.Tablet, Layout.Browser)) {
            val page = Page(layout) { LiveApp(layout, it.controller) }
            page.controller.cast.attach(ConnectedSender())
            page.clock.settle()
            page.covered("the expanded cast controller", raise = page::cast, lower = page.controller.cast::collapse) { page.described("Close") }
        }
    }

    private fun desktopWithTv(): Page {
        val watch = WatchOnTvState(object : DeviceRecordStore {
            override fun read(): String? = null
            override fun write(value: String) = Unit
        })
        watch.addOrSelect(livingRoom)
        return Page(Layout.Desktop) { CompositionLocalProvider(LocalWatchOnTv provides watch) { LiveDesktop(it.controller) } }
    }

    private fun Page.click(name: String) = checkNotNull(nodes().last { node -> node.config.contains(SemanticsActions.OnClick) &&
        name in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.config[SemanticsActions.OnClick].action)()

    @Test fun theDesktopTvRemoteClosesTheKeyboard() {
        val page = desktopWithTv()
        page.covered("the TV remote", raise = { page.click("TV remote") }, lower = { page.click("Close remote") }, titleBarInUse = true) {
            page.described("Close remote")
        }
    }

    @Test fun theDesktopTvRemoteLeavesTheTitleBarItsFocus() = desktopWithTv().use { page ->
        fun open() { page.click("TV remote"); page.until("the TV remote") { page.described("Close remote") }; page.settle() }
        fun close() { page.click("Close remote"); page.until("the page") { !page.described("Close remote") }; page.settle() }
        page.until("the page's field") { page.field() != null }
        page.pickField("the field's keyboard")
        open()
        assertFalse(page.focused)
        close()
        assertTrue(page.focused, "the field has its focus back: ${page.holdingFocus()}")

        open()
        page.focusTitleBarField()
        page.until("the title bar's search") { page.otherFieldFocused() }
        close()
        assertTrue(page.otherFieldFocused() && !page.focused, "the title bar's search keeps the focus: ${page.holdingFocus()}")
    }

    private fun backOnItsControl(start: Start) {
        val landed = WayOut.entries.associateWith { way ->
            var focus = emptyList<String>()
            tvRemote(start) {
                val screen = controller.state.value.screen
                updateFromThePrompt(way)
                focus = holdingFocus()
                assertEquals(screen, controller.state.value.screen, "$way on ${start.name} opens nothing behind the Updating screen")
            }
            focus
        }
        assertEquals(emptyMap(), landed.filterValues { it.size != 1 || start.name !in it.single() },
            "${start.name} had the focus and has it again, without a key press")
    }

    @Test fun theRemoteIsBackOnAHomeCardAfterTheUpdatingScreen() = backOnItsControl(homeCard)

    @Test fun theRemoteIsBackOnAHomeCardAfterTheUpdatingScreenWithACrashCardUp() = backOnItsControl(homeCardWithACrashCard)

    @Test fun aCrashCardBehindTheUpdatingScreenIsOutOfReach() = tvRemote(homeCardWithACrashCard) {
        updates.installGate = CompletableDeferred()
        promptAllowed = true
        until("the update prompt") { holds("Install") }
        press(Key.Enter)
        until("the Updating screen") { updatingShown }
        settle()
        for (key in listOf(null, Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.Enter)) {
            if (key != null) press(key)
            assertFalse(holds("Send report"), "$key behind the Updating screen: ${holdingFocus()}")
        }
        assertNotNull(controller.state.value.pendingCrashReport, "OK on the Updating screen answers no crash card")
    }

    @Test fun theRemoteIsBackOnATopBarTabAfterTheUpdatingScreen() = backOnItsControl(topBarTab)

    @Test fun theRemoteIsBackOnASettingsRowAfterTheUpdatingScreen() = backOnItsControl(settingsRow)

    @Test fun theRemoteIsBackOnAGuideChannelAfterTheUpdatingScreen() = backOnItsControl(guideChannel)

    @Test fun theRemoteIsOnThePageWhenItsControlWentAwayBehindTheUpdatingScreen() = tvRemote(homeCard) {
        updates.installGate = CompletableDeferred()
        update()
        until("the Updating screen") { updatingShown }
        settle()
        controller.mutable.value = controller.state.value.copy(home = home(31))
        until("the new Home") { "Row 31" in texts() }
        updates.installResult!!(InstallResult.Cancelled)
        updates.installGate!!.complete(Unit)
        until("the page without the Updating screen") { !updatingShown }
        settle()
        assertTrue(holdingFocus().singleOrNull()?.isNotBlank() == true, "the remote is on a control of the new page: ${holdingFocus()}")
    }

    @Test fun theKeyboardIsBackOnItsControlOnDesktop() = Page(Layout.Desktop, start = tvHome) { page ->
        AppWithUpdates(page.updater, television = false, promptAllowed = false) { LiveDesktop(page.controller) }
    }.use { page ->
        page.updater.foreground(playing = false)
        page.clock.settle()
        page.until("Home") { "Row 1" in page.texts() }
        page.walk(Key.Tab, "Movies")
        page.updates.installAllowed = false
        page.update()
        page.until("the Updating screen") { page.updatingShown }
        page.settle()
        assertFalse(page.holds("Movies"))
        page.updater.dismissPendingInstall()
        page.until("the page without the Updating screen") { !page.updatingShown }
        page.settle()
        assertTrue(page.holds("Movies"), "focus after the Updating screen: ${page.holdingFocus()}")
    }

    private companion object {
        const val SETTLE_FRAMES = 12
        const val MOST_PRESSES = 20
    }
}
