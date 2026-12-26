@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.viptv.app.components.back
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.crash.CrashReport
import org.viptv.app.features.settings.DeviceRecordStore
import org.viptv.app.features.settings.LocalTvDisplayState
import org.viptv.app.features.settings.TvDisplayPreferences
import org.viptv.app.features.settings.TvDisplayState
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.updates.AppUpdater
import org.viptv.app.updates.AppWithUpdates
import org.viptv.app.updates.UpdateFeeds
import org.viptv.app.updates.UpdateStatus
import org.viptv.engine.wire.HomeSnapshot
import java.io.Closeable
import java.io.File
import kotlin.test.assertTrue

internal class TvCornerScene(images: DeterministicImageLoaderRule, textScale: Float, density: Float = 2f,
    val display: TvDisplayState = TvDisplayState(TvDisplayPreferences(), MemoryDisplayStore())) : Closeable {
    private val clock = ControllerClock()
    private val controller = ApplicationController(clock.scope, NoSession)
    private val updates = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var platform = newPlatform()
    private var updater by mutableStateOf(AppUpdater(platform, updates) { UpdateFeeds("https://viptv.example/update.json") })
    private val allowed = mutableStateOf(false)
    private var frame = 0L
    private var focusManager: FocusManager? = null
    private var dispatcher: androidx.navigationevent.NavigationEventDispatcher? = null
    private val scene = uiScene((960 * density).toInt(), (540 * density).toInt(), Density(density)) {
        CompositionLocalProvider(LocalDensity provides Density(density, textScale), LocalTvDisplayState provides display) {
            focusManager = LocalFocusManager.current
            dispatcher = androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
            AppWithUpdates(updater, television = true, promptAllowed = allowed.value) {
                App(television = true, providedController = controller, manageControllerLifecycle = false)
            }
        }
    }

    init {
        requireUiThread()
    }

    private fun newPlatform() = FakeUpdatePlatform(feedJson(1301)).apply { downloadGate = CompletableDeferred() }

    private fun newUpdater() = AppUpdater(platform, updates) { UpdateFeeds("https://viptv.example/update.json") }

    fun frames(count: Int = 1) = repeat(count) { scene.renderChangedFrame(frame++ * FRAME_NANOS) }

    private fun nodesFor(index: Int): List<SemanticsNode> =
        scene.semanticsOwners.toList()[index].getAllSemanticsNodes(false).filter { it.layoutInfo.isPlaced }

    val nodes: List<SemanticsNode> get() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }.filter { it.layoutInfo.isPlaced }

    private fun label(node: SemanticsNode): String = buildList {
        fun collect(n: SemanticsNode) {
            addAll(n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty())
            addAll(n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
            n.config.getOrNull(SemanticsProperties.TestTag)?.let(::add)
            n.children.forEach(::collect)
        }
        collect(node)
    }.joinToString(" ")

    val pageNodes: List<SemanticsNode> get() = nodesFor(0)

    fun rect(node: SemanticsNode) = Rect(node.positionInRoot, Size(node.size.width.toFloat(), node.size.height.toFloat()))

    fun bounds(tag: String): Rect? {
        scene.semanticsOwners.toList().forEachIndexed { index, owner ->
            val node = owner.getAllSemanticsNodes(false).firstOrNull {
                it.layoutInfo.isPlaced && it.config.getOrNull(SemanticsProperties.TestTag) == tag
            } ?: return@forEachIndexed
            return rect(node)
        }
        return null
    }

    fun focusedIn(owner: Int): SemanticsNode? =
        if (scene.semanticsOwners.toList().size > owner) nodesFor(owner).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true } else null

    fun focused(): SemanticsNode? = scene.semanticsOwners.toList().indices.reversed()
        .firstNotNullOfOrNull { focusedIn(it) }

    fun focusedLabel(): String = focused()?.let(::label).orEmpty()

    fun focusedName(): String {
        val node = focused() ?: return "nothing"
        val described = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        return described.joinToString(" ").ifEmpty { label(node) }
    }

    fun focusedTag(): String? = focused()?.config?.getOrNull(SemanticsProperties.TestTag)

    fun pageFocusedLabel(): String? = focusedIn(0)?.let(::label)

    fun until(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 60_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out waiting for $what (focus: ${focusedLabel()}, page: ${pageFocusedLabel()}, update=${bounds("app-update-prompt")}, crash=${bounds("crash-report-prompt")})" }
            frames(2)
        }
    }

    val screen: Screen get() = controller.state.value.screen

    fun open(screen: Screen = Screen.Home, home: HomeSnapshot = PreviewData.home) {
        open(ApplicationState(screen = screen, selectedProfile = PreviewData.profile.id,
            profiles = PreviewData.profiles, home = home, detail = PreviewData.detail, preferences = PreferencesSnapshot()))
    }

    fun open(page: ApplicationState) {
        controller.mutable.value = page
        if (page.screen == Screen.Home) until("the TV Home") { nodes.any { label(it).contains("Movies") } }
        until("the ${page.screen} focus") { focused() != null }
        frames(150)
    }

    fun focus(label: String) {
        val node = nodes.first { label(it) == label && it.config.contains(SemanticsActions.RequestFocus) }
        assertTrue(node.config[SemanticsActions.RequestFocus].action!!.invoke(), "$label takes focus")
        frames(4)
    }

    fun press(key: Key) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        val direction = when (key) {
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            Key.DirectionLeft -> FocusDirection.Left
            Key.DirectionRight -> FocusDirection.Right
            else -> null
        }
        if (!consumed) {
            if (direction != null) requireNotNull(focusManager).moveFocus(direction)
            else if (key == Key.Back) requireNotNull(dispatcher).back()
        }
        frames(4)
    }

    fun go(key: Key): String {
        press(key)
        frames(8)
        return focusedName()
    }

    fun toTheEnd(key: Key): List<String> = buildList {
        var control = focused()?.id
        repeat(60) {
            val name = go(key)
            val next = focused()?.id
            if (next == control) return@buildList
            control = next
            add(name)
        }
        error("$key never reaches an end: $this")
    }

    fun outage(up: Boolean) {
        controller.mutable.value = controller.state.value.copy(backendUnreachableSince = if (up) 1_760_000_000_000L else null,
            backendRetrySeconds = if (up) 20 else 0)
        frames(8)
    }

    fun crash(up: Boolean) {
        controller.mutable.value = controller.state.value.copy(pendingCrashReport = if (up) CrashReport() else null)
        frames(2)
    }

    fun update() {
        updater.foreground(playing = false)
        allowed.value = true
        frames(2)
    }

    fun anotherUpdate() {
        platform = newPlatform()
        updater = newUpdater()
        update()
    }

    fun requiredUpdate(up: Boolean) {
        controller.mutable.value = controller.state.value.copy(updateRequired = up)
        frames(4)
    }

    fun signedOut() {
        controller.mutable.value = ApplicationState(screen = Screen.Connect)
        frames(8)
    }

    fun updating(allowedInstall: Boolean = true) {
        updater.foreground(playing = false)
        allowed.value = true
        until("an offered update") { updater.state.value.status is UpdateStatus.Available }
        platform.installAllowed = allowedInstall
        platform.installGate = CompletableDeferred()
        platform.installProgress = 50L
        platform.downloadGate?.complete(Unit)
        updater.accept()
        until("the Updating screen") { bounds("app-updating") != null }
    }

    fun pngBytes(): ByteArray {
        val bytes = scene.render(frame++ * 16_666_667L).use { it.encodeToData()!!.bytes }
        pumpSceneEvents()
        return bytes
    }

    fun capture(name: String) {
        val dir = System.getenv("VIPTV_TV_CORNER_CAPTURE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        scene.render(frame++ * 16_666_667L).use { image -> image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) } }
        pumpSceneEvents()
    }

    override fun close() {
        scene.close()
        clock.close()
        updates.cancel()
    }
}

private object NoSession : RemoteSessionStore {
    override suspend fun read(): SavedRemoteSession? = null
    override suspend fun save(session: SavedRemoteSession) = Unit
    override suspend fun clear() = Unit
}

private class MemoryDisplayStore(var raw: String? = null) : DeviceRecordStore {
    override fun read() = raw
    override fun write(value: String) { raw = value }
}
