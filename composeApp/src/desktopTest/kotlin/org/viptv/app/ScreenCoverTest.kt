package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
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

    private inner class Page(val layout: Layout, private val titleBar: Boolean = false,
        content: @Composable (Page) -> Unit) : AutoCloseable {
        val clock = ControllerClock()
        private val remote = RemoteConnection("https://watch.example", NoSession,
            clock.server { respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json")) }, browserMode = false)
        val controller = ApplicationController(clock.scope, NoSession).also { it.connection = remote; it.mutable.value = live }
        val updates = FakeUpdatePlatform(feedJson(1301)).apply { verified += 1301 }
        val updater = AppUpdater(updates, clock.scope) { "https://viptv.example/updates/android/update.json" }
        val keyboard = Keyboard()
        lateinit var focus: FocusManager
        private var frame = 0L
        private val scene = uiScene(layout.width, layout.height) {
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
        fun clickField() = checkNotNull(edit()[SemanticsActions.OnClick].action)()
        fun pickField(what: String) = until(what) { if (!focused) focusField(); focused && keyboard.sessions == 1 }
        fun type(value: String) = checkNotNull(edit()[SemanticsActions.SetText].action)(AnnotatedString(value))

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

    @Test fun theDesktopTvRemoteClosesTheKeyboard() {
        val watch = WatchOnTvState(object : DeviceRecordStore {
            override fun read(): String? = null
            override fun write(value: String) = Unit
        })
        watch.addOrSelect(livingRoom)
        val page = Page(Layout.Desktop) { CompositionLocalProvider(LocalWatchOnTv provides watch) { LiveDesktop(it.controller) } }
        fun click(name: String) = checkNotNull(page.nodes().last { node -> node.config.contains(SemanticsActions.OnClick) &&
            name in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.config[SemanticsActions.OnClick].action)()
        page.covered("the TV remote", raise = { click("TV remote") }, lower = { click("Close remote") }, titleBarInUse = true) { page.described("Close remote") }
    }

    private companion object { const val SETTLE_FRAMES = 12 }
}
