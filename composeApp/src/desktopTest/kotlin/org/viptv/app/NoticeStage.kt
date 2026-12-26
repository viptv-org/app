@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import org.jetbrains.skia.Bitmap
import org.viptv.app.cast.CastDevice
import org.viptv.app.cast.CastEvent
import org.viptv.app.cast.CastLink
import org.viptv.app.cast.CastLoad
import org.viptv.app.cast.CastSender
import org.viptv.app.cast.CastTarget
import org.viptv.app.components.BottomBarHeight
import org.viptv.app.components.DockElement
import org.viptv.app.components.LocalKeyboardInsets
import org.viptv.app.components.LocalSystemBarInsets
import org.viptv.app.components.NOTICE_UNDO_LABEL
import org.viptv.app.components.NoticeLayer
import org.viptv.app.components.phoneDestinations
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.crash.CrashReport
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.features.settings.LocalSystemReducedMotion
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import org.viptv.app.updates.AppUpdater
import org.viptv.app.updates.AppWithUpdates
import org.viptv.app.updates.UpdateFeeds
import org.viptv.app.updates.UpdateVerificationException
import java.io.File
import kotlin.test.assertTrue

internal class NoticeLayout(val name: String, val width: Int, val height: Int, val kind: Kind, val textSizes: List<Float>,
    val left: Int = 0, val top: Int = 0, val bottom: Int = 0) {
    enum class Kind { Touch, Desktop, Web, Television }

    val bars = WindowInsets(left, top, 0, bottom)
    fun tabBar(screen: Screen): Rect? = Rect(left.toFloat(), height - bottom - BottomBarHeight.value, width.toFloat(), height.toFloat())
        .takeIf { bottomBarShown(screen, width - left < 640, kind == Kind.Web, kind == Kind.Desktop) }

    override fun toString() = name

    companion object {
        private val touchText = listOf(1f, 1.3f, 2f)
        val all = listOf(
            NoticeLayout("phone-390", 390, 844, Kind.Touch, touchText, top = 40, bottom = 24),
            NoticeLayout("phone-360", 360, 640, Kind.Touch, touchText, top = 24, bottom = 48),
            NoticeLayout("phone-landscape", 852, 393, Kind.Touch, touchText, left = 40, top = 24, bottom = 24),
            NoticeLayout("phone-landscape-small", 640, 360, Kind.Touch, touchText, top = 24, bottom = 24),
            NoticeLayout("tablet-portrait", 800, 1280, Kind.Touch, touchText),
            NoticeLayout("tablet-landscape", 1280, 800, Kind.Touch, touchText),
            NoticeLayout("desktop-1280", 1280, 800, Kind.Desktop, listOf(1f)),
            NoticeLayout("desktop-smallest", 420, 360, Kind.Desktop, listOf(1f)),
            NoticeLayout("web-1280", 1280, 800, Kind.Web, listOf(1f)),
            NoticeLayout("web-390", 390, 844, Kind.Web, listOf(1f)),
            NoticeLayout("tv", 1920, 1080, Kind.Television, listOf(1f, 1.15f, 1.3f)))

        fun named(name: String) = all.first { it.name == name }
    }
}

private const val DRAG_STEPS = 12

internal class NoticeStage(val layout: NoticeLayout, images: DeterministicImageLoaderRule) : AutoCloseable {
    init { requireUiThread() }

    private val television = layout.kind == NoticeLayout.Kind.Television
    private val network = MutableStateFlow(DownloadNetwork.Unmetered)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val controller = ApplicationController(scope, NoSession,
        downloads = if (layout.kind != NoticeLayout.Kind.Touch) null else DownloadEngine(NoFiles,
            HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }), network, scope, clock = { FakeDownloads.NOW }))
    private lateinit var updates: FakeUpdatePlatform
    private var updater by mutableStateOf(newUpdater())
    private val updatePrompt = mutableStateOf(false)
    private var frame = 0L
    private val text = mutableFloatStateOf(1f)
    var keyboard by mutableIntStateOf(0)
    var reducedMotion by mutableStateOf<Boolean?>(null)
    private val scene = uiScene(layout.width, layout.height) {
        CompositionLocalProvider(LocalDensity provides Density(1f, text.floatValue), LocalSystemBarInsets provides layout.bars,
            LocalKeyboardInsets provides WindowInsets(bottom = keyboard), LocalSystemReducedMotion provides reducedMotion) {
            AppWithUpdates(updater, television, promptAllowed = updatePrompt.value) {
                App(television = television, browser = layout.kind == NoticeLayout.Kind.Web, desktopChrome = layout.kind == NoticeLayout.Kind.Desktop,
                    providedController = controller, manageControllerLifecycle = false)
            }
        }
    }
    private fun newUpdater(): AppUpdater {
        updates = FakeUpdatePlatform(feedJson(1301)).apply { downloadGate = CompletableDeferred() }
        return AppUpdater(updates, scope) { UpdateFeeds("https://viptv.example/update.json") }
    }

    val screen get() = controller.state.value.screen
    val name get() = "${layout.name} at text ${text.floatValue} on $screen"

    fun open(screen: Screen, textSize: Float) {
        text.floatValue = textSize
        updatePrompt.value = false
        controller.mutable.value = ApplicationState(screen = screen, selectedProfile = PreviewData.profile.id, profiles = PreviewData.profiles,
            home = PreviewData.home, detail = PreviewData.detail)
        frames(2)
    }
    fun banner(up: Boolean) {
        network.value = if (up) DownloadNetwork.None else DownloadNetwork.Unmetered
        controller.mutable.value = controller.state.value.copy(offline = up && layout.kind == NoticeLayout.Kind.Touch,
            offlineCause = if (layout.kind == NoticeLayout.Kind.Touch) OfflineCause.NoNetwork else OfflineCause.ServerUnreachable,
            backendUnreachableSince = if (up) FakeDownloads.NOW else null)
    }
    fun notice(shown: AppNotice?) { controller.mutable.value = controller.state.value.copy(notice = shown) }
    fun crash(up: Boolean) { controller.mutable.value = controller.state.value.copy(pendingCrashReport = if (up) CrashReport() else null) }
    fun findingSource(up: Boolean) {
        controller.mutable.value = controller.state.value.copy(findingSources = up, sourceTitle = if (up) PreviewData.home.rows.first().cards.first() else null)
    }
    fun update(downloading: Boolean) {
        updater.foreground(playing = false)
        if (downloading) updater.accept()
        updatePrompt.value = true
    }
    fun updateReady() { updates.verified += 1301; update(downloading = false) }
    fun updateFailed() {
        updates.downloadGate = null
        updates.downloadOutcomes += UpdateVerificationException("damaged")
        update(downloading = true)
    }
    fun updateDownloaded() { updates.downloadGate!!.complete(Unit) }
    val installs get() = updates.installs.size
    fun rolledBack() = updater.announceRolledBack("0.1.1301", 1301)
    fun updateRequired(up: Boolean) { controller.mutable.value = controller.state.value.copy(updateRequired = up) }
    fun updateGone() { updatePrompt.value = false; updater = newUpdater() }
    fun updated() = updater.announceUpdated("0.1.1301")
    fun retrying(on: Boolean) { controller.mutable.value = controller.state.value.copy(offlineRetrying = on) }
    fun serverUnreachable() {
        network.value = DownloadNetwork.Unmetered
        controller.mutable.value = controller.state.value.copy(offlineCause = OfflineCause.ServerUnreachable)
    }
    fun cast(up: Boolean, target: CastTarget = CastTarget(PreviewData.home.rows.first().cards.first())) {
        if (up) {
            val page = controller.state.value
            controller.cast.attach(LivingRoomTv)
            controller.cast.cast(target)
            controller.cast.collapse()
            controller.mutable.value = page
        } else controller.cast.stop()
    }
    fun castHears(event: CastEvent) { assertTrue(LivingRoomTv.events.tryEmit(event)); controller.cast.collapse() }
    fun castMessageGone() { controller.cast.dismissNotice(); cast(false) }
    fun castTakenOver() {
        cast(true)
        castHears(CastEvent.Lost(otherSender = true))
    }
    fun frames(count: Int) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
    fun scroll(by: Float, at: Offset = Offset(layout.width / 2f, layout.height / 2f)) =
        scene.sendPointerEvent(PointerEventType.Scroll, at, scrollDelta = Offset(0f, by), timeMillis = frame * 16)
    fun tap(at: Offset) {
        val mouse = layout.kind != NoticeLayout.Kind.Touch
        for (type in listOf(PointerEventType.Press, PointerEventType.Release)) {
            scene.sendPointerEvent(type, at, type = if (mouse) PointerType.Mouse else PointerType.Touch, timeMillis = frame * 16,
                button = PointerButton.Primary.takeIf { mouse })
            frames(1)
        }
    }
    fun drag(from: Offset, by: Float, letGo: Boolean = false) {
        fun touch(type: PointerEventType, y: Float) = scene.sendPointerEvent(type, Offset(from.x, y), type = PointerType.Touch, timeMillis = frame * 16)
        touch(PointerEventType.Press, from.y)
        repeat(DRAG_STEPS) { step -> frames(1); touch(PointerEventType.Move, from.y + by * (step + 1) / DRAG_STEPS) }
        frames(if (letGo) 1 else 12)
        touch(PointerEventType.Release, from.y + by)
    }

    fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }.filter { it.layoutInfo.isPlaced }
    val SemanticsNode.bounds get() = Rect(positionInRoot, Size(size.width.toFloat(), size.height.toFloat()))
    fun tagged(vararg tags: String): Rect? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) in tags }?.bounds
    fun bannerBounds() = tagged("offline-banner")
    fun noticeBounds() = tagged("notice-toast")
    fun castToastBounds() = tagged("cast-notice-toast")
    fun castMiniBounds() = nodes().firstOrNull { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open the cast controller" }?.bounds
    fun tabTop() = nodes().first { it.config.getOrNull(SemanticsActions.OnClick) != null && (listOf(it) + it.children).any { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { label -> label.text == "Home" } } }.bounds.top
    private fun SemanticsNode.says(label: String): Boolean =
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == label } ||
            config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } ||
            children.any { it.says(label) }

    fun railControls(): List<Rect> {
        if (layout.kind != NoticeLayout.Kind.Touch || layout.tabBar(screen) != null || screen == Screen.Details) return emptyList()
        val labels = phoneDestinations.map { it.label } + "Settings"
        val controls = nodes().filter { it.config.getOrNull(SemanticsActions.OnClick) != null && it.bounds.right < 200 }
            .filter { node -> labels.any { node.says(it) } }.map { it.bounds }
        assertTrue(controls.size >= labels.size, "$name: found ${controls.size} rail controls, the rail shows ${labels.size}: ${labels.joinToString()}")
        return controls
    }

    fun messageIn(tag: String): TextLayoutResult? {
        val toast = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag } ?: return null
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text != NOTICE_UNDO_LABEL }) node
            else node.children.firstNotNullOfOrNull(::find)
        val results = mutableListOf<TextLayoutResult>()
        find(toast)?.config?.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        return results.firstOrNull()
    }

    class Bar(val bounds: Rect, val texts: List<BarText>)
    class BarText(val text: String, val layout: TextLayoutResult, val bounds: Rect, val seen: Rect, val control: Rect?)

    private fun LayoutInfo.dock() = getModifierInfo().firstNotNullOfOrNull { it.modifier as? DockElement }?.takeIf { it.layer == NoticeLayer.Bar }
    private val SemanticsNode.around get() = generateSequence<LayoutInfo>(layoutInfo) { it.parentInfo }

    fun dockedBars(): List<Bar> = nodes().mapNotNull { node -> node.around.firstOrNull { it.dock() != null }?.let { it to node } }.groupBy({ it.first }, { it.second })
        .map { (info, inside) ->
            val at = info.coordinates.positionInRoot()
            val fade = info.dock()!!.fade.value
            Bar(Rect(at.x, at.y + fade, at.x + info.width, at.y + info.height), inside.mapNotNull { node ->
                val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: return@mapNotNull null
                val results = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
                val control = generateSequence(node) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null }
                results.firstOrNull()?.let { BarText(text, it, node.bounds, node.boundsInRoot, control?.bounds) }
            })
        }

    fun lowestOnThePage(): Float = nodes().filter { node -> node.children.isEmpty() && node.around.none { it.dock() != null } &&
        (node.config.getOrNull(SemanticsProperties.Text) != null || node.config.getOrNull(SemanticsActions.OnClick) != null) }.maxOf { it.bounds.bottom }

    fun count(text: String) = nodes().count { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }

    fun pixels(): Bitmap = image().use(Bitmap::makeFromImage)
    fun capture(file: File) = image().use { image -> image.encodeToData()!!.use { file.writeBytes(it.bytes) } }
    private fun image() = scene.render(frame++ * FRAME_NANOS).also { pumpSceneEvents() }

    override fun close() { scene.close(); scope.cancel() }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private object LivingRoomTv : CastSender {
        override val link = MutableStateFlow<CastLink>(CastLink.Connected(CastDevice("Living Room TV")))
        override val events = MutableSharedFlow<CastEvent>(extraBufferCapacity = 1)
        override fun choose() = Unit
        override suspend fun load(load: CastLoad) = Unit
        override fun send(message: JsonObject) = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun seek(positionMillis: Long) = Unit
        override fun volume(level: Float) = Unit
        override fun mute(muted: Boolean) = Unit
        override fun tracks(active: List<Long>) = Unit
        override fun unload() = Unit
        override fun end() = Unit
        override fun leave() = Unit
        override fun reconnect() = Unit
    }

    private object NoFiles : DownloadFiles {
        override fun size(name: String) = 0L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = Unit
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) = Unit
        override fun read(name: String): ByteArray? = null
        override fun delete(name: String) = Unit
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 0L
        override fun readBook(): String? = null
        override fun writeBook(text: String) = Unit
    }
}
