package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.features.remote.VizioRemoteEngine
import org.viptv.app.features.settings.DeviceRecordStore
import org.viptv.app.features.settings.LocalWatchOnTv
import org.viptv.app.features.settings.SettingsRoute
import org.viptv.app.features.settings.VizioTv
import org.viptv.app.features.settings.WatchOnTvState
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.VizioControllerOutput
import org.viptv.engine.wire.VizioControllerOutputKind
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopVizioWiringUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val livingRoom = VizioTv("Living Room", "https://192.168.1.20:7345", "V4K55X-0804")

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class MemoryWatchStore(var raw: String? = null) : DeviceRecordStore {
        override fun read(): String? = raw
        override fun write(value: String) { raw = value }
    }

    private class FakeRemoteEngine : VizioRemoteEngine {
        val operations = RecordedList<Pair<String, JsonObject>>()
        override suspend fun run(operation: String, input: JsonObject): VizioControllerOutput {
            operations += operation to input
            return VizioControllerOutput(VizioControllerOutputKind.COMPLETE, null, null, null, null, false)
        }
        override fun close() = Unit
    }

    private class Probe(val scene: ImageComposeScene, val clock: ControllerClock? = null) {
        private var frame = 0L
        fun frames(count: Int = 16) { repeat(count) { clock?.settle(); scene.renderFrame(frame++ * 16_666_667L); clock?.settle() } }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }
        fun descriptions(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        fun hasText(value: String) = value in texts()
        fun hasDescription(value: String) = value in descriptions()

        fun clickText(value: String) {
            frame = scene.clickWhenReady(what = "clickable text '$value'", from = frame, click = { node ->
                assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke(), "Failed to click \"$value\"")
            }) {
                nodes().firstOrNull {
                    it.config.contains(SemanticsActions.OnClick) &&
                        it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == value } == true
                }
            }
            frames()
        }

        fun clickDescription(value: String) {
            frame = scene.clickWhenReady(what = "clickable description '$value'", from = frame, click = { node ->
                assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke(), "Failed to click \"$value\"")
            }) {
                nodes().firstOrNull {
                    it.config.contains(SemanticsActions.OnClick) &&
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(value) == true
                }
            }
            frames()
        }

        fun await(what: String, condition: () -> Boolean) {
            frame = if (clock != null) scene.renderUntil(clock, timeout = 10.seconds, from = frame, what = { what }, condition = condition)
            else scene.renderUntil(timeout = 10.seconds, from = frame, what = what, condition = condition)
        }
    }

    @Test fun desktopSettingsShowsWatchOnTvAndOpensVizioSetupFlow() {
        val clock = ControllerClock()
        val scope = clock.scope
        val controller = ApplicationController(scope, NoSession).also {
            it.mutable.value = ApplicationState(
                screen = Screen.Settings,
                navBack = listOf(BackEntry(Screen.Home)),
                selectedProfile = "1",
                localMode = true,
            )
        }
        val unpaired = mutableListOf<VizioTv>()
        val watchState = WatchOnTvState(MemoryWatchStore()) { unpaired += it }
        val scene = uiScene(1440, 1200) {
            val state by controller.state.collectAsState()
            CompositionLocalProvider(LocalWatchOnTv provides watchState) {
                ViptvTheme(pointer = true) {
                    SettingsRoute(state, controller, browser = false, television = false, desktop = true)
                }
            }
        }
        val probe = Probe(scene, clock)
        try {
            probe.await("Watch on TV row in desktop settings rail") { probe.hasText("Watch on TV") }
            assertTrue(probe.hasText("THIS DEVICE"), probe.texts().toString())
            probe.clickText("Watch on TV")
            probe.await("Vizio setup intro") { probe.hasText("Set up a TV") }
            assertFalse(probe.hasText("Watch on TV isn't available on this device."), probe.texts().toString())

            // Once paired, Watch on TV shows paired TV management.
            watchState.addOrSelect(livingRoom)
            probe.await("Paired TVs list") { probe.hasText("Paired TVs") && probe.hasText("Living Room") }
            assertTrue(probe.hasText("Add a TV"), probe.texts().toString())
            assertTrue(probe.hasText("Pair again"), probe.texts().toString())
            probe.clickText("Forget Living Room")
            assertTrue(probe.hasText("Set up a TV"), "The forgotten TV leaves at once: ${probe.texts()}")
            assertEquals(listOf(livingRoom), unpaired)
        } finally {
            scene.close()
            controller.disconnect()
            clock.close()
        }
    }

    @Test fun desktopTitleBarRemoteButtonShowsWhenPairedAndOpensWorkingRemoteOverlay() {
        val clock = ControllerClock()
        val scope = clock.scope
        val controller = ApplicationController(scope, NoSession).also {
            it.mutable.value = ApplicationState(
                screen = Screen.Home,
                profiles = listOf(PreviewData.profile),
                selectedProfile = PreviewData.profile.id,
                home = PreviewData.home,
            )
        }
        val watchState = WatchOnTvState(MemoryWatchStore())
        val fakeEngine = FakeRemoteEngine()
        val requestedOrigins = mutableListOf<String>()
        val scene = uiScene(1440, 960) {
            CompositionLocalProvider(LocalWatchOnTv provides watchState) {
                DesktopShell(
                    controller = controller,
                    globalBack = GlobalBack(controller),
                    mac = false,
                    controls = DesktopWindowControls(minimize = {}, maximize = {}, close = {}),
                    manageControllerLifecycle = false,
                    remoteEngineFactory = { origin -> requestedOrigins += origin; fakeEngine },
                )
            }
        }
        val probe = Probe(scene, clock)
        try {
            probe.frames()
            assertFalse(probe.hasDescription("TV remote"), "Title bar hides TV remote before a TV is paired")

            watchState.addOrSelect(livingRoom)
            probe.await("TV remote title-bar button") { probe.hasDescription("TV remote") }

            probe.clickDescription("TV remote")
            probe.await("connected TV remote overlay") { probe.hasText("Living Room") && probe.hasText("OK") }
            assertEquals(listOf(livingRoom.origin), requestedOrigins)

            probe.clickText("OK")
            probe.await("OK key sent to remote engine") {
                fakeEngine.operations.any { it.first == "key" && it.second["key"]?.jsonPrimitive?.content == "OK" }
            }

            probe.clickDescription("Close remote")
            probe.await("remote overlay dismissed") { !probe.hasText("V4K55X-0804") }

            // Opening again and choosing Add a TV navigates to Desktop Settings -> Watch on TV.
            probe.clickDescription("TV remote")
            probe.await("remote overlay reopened") { probe.hasText("Living Room") }
            probe.clickText("Living Room")
            probe.await("device picker opened") { probe.hasText("Paired devices") && probe.hasText("Add a TV") }
            probe.clickText("Add a TV")
            probe.await("Watch on TV setup screen in Settings") {
                controller.state.value.screen == Screen.Settings && probe.hasText("Set up a TV")
            }
        } finally {
            scene.close()
            controller.disconnect()
            clock.close()
        }
    }
}
