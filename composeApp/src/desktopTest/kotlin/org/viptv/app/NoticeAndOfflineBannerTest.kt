@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.viptv.app.cast.CastDevice
import org.viptv.app.cast.CastEvent
import org.viptv.app.cast.CastLink
import org.viptv.app.cast.CastLoad
import org.viptv.app.cast.CastSender
import org.viptv.app.cast.CastTarget
import org.viptv.app.components.BottomBarHeight
import org.viptv.app.components.LocalSystemBarInsets
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestTimeout(180)
class NoticeAndOfflineBannerTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class Kind { Touch, Desktop, Web, Television }

    private class Layout(val name: String, val width: Int, val height: Int, val kind: Kind, val textSizes: List<Float>,
        val left: Int = 0, val top: Int = 0, val bottom: Int = 0) {
        val bars = WindowInsets(left, top, 0, bottom)
        fun floor(screen: Screen) = height - bottom - if (bottomBarShown(screen, width < 640, kind == Kind.Web, kind == Kind.Desktop)) BottomBarHeight.value else 0f
    }

    private val layouts = listOf(
        Layout("phone-390", 390, 844, Kind.Touch, touchText, top = 40, bottom = 24),
        Layout("phone-360", 360, 640, Kind.Touch, touchText, top = 24, bottom = 48),
        Layout("phone-landscape", 852, 393, Kind.Touch, touchText, left = 40, top = 24, bottom = 24),
        Layout("phone-landscape-small", 640, 360, Kind.Touch, touchText, top = 24, bottom = 24),
        Layout("tablet-portrait", 800, 1280, Kind.Touch, touchText),
        Layout("tablet-landscape", 1280, 800, Kind.Touch, touchText),
        Layout("desktop-1280", 1280, 800, Kind.Desktop, listOf(1f)),
        Layout("desktop-smallest", 420, 360, Kind.Desktop, listOf(1f)),
        Layout("web-1280", 1280, 800, Kind.Web, listOf(1f)),
        Layout("web-390", 390, 844, Kind.Web, listOf(1f)),
        Layout("tv", 1920, 1080, Kind.Television, listOf(1f, 1.15f, 1.3f)))

    private val notices = listOf(AppNotice(ADDED_TO_MY_LIST, serial = 1L), AppNotice(LONG, serial = 2L),
        AppNotice(REMOVED_FROM_MY_LIST, NoticeAction.Undo, 3L), AppNotice(LONG, NoticeAction.Undo, 4L))

    private inner class Shown(val layout: Layout) : AutoCloseable {
        private val network = MutableStateFlow(DownloadNetwork.Unmetered)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, NoSession,
            downloads = if (layout.kind != Kind.Touch) null else DownloadEngine(NoFiles, HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }),
                network, scope, clock = { FakeDownloads.NOW }))
        private var frame = 0L
        private val text = mutableFloatStateOf(1f)
        private val scene = ImageComposeScene(layout.width, layout.height, Density(1f)) {
            CompositionLocalProvider(LocalDensity provides Density(1f, text.floatValue), LocalSystemBarInsets provides layout.bars) {
                App(television = layout.kind == Kind.Television, browser = layout.kind == Kind.Web, desktopChrome = layout.kind == Kind.Desktop,
                    providedController = controller, manageControllerLifecycle = false)
            }
        }
        private val screen get() = controller.state.value.screen
        private val name get() = "${layout.name} at text ${text.floatValue} on $screen"

        fun open(screen: Screen, textSize: Float) {
            text.floatValue = textSize
            controller.mutable.value = ApplicationState(screen = screen, selectedProfile = PreviewData.profile.id, profiles = PreviewData.profiles,
                home = PreviewData.home, detail = PreviewData.detail)
            frames(2)
        }
        fun banner(up: Boolean) {
            network.value = if (up) DownloadNetwork.None else DownloadNetwork.Unmetered
            controller.mutable.value = controller.state.value.copy(offline = up && layout.kind == Kind.Touch,
                offlineCause = if (layout.kind == Kind.Touch) OfflineCause.NoNetwork else OfflineCause.ServerUnreachable,
                backendUnreachableSince = if (up) FakeDownloads.NOW else null)
        }
        fun notice(shown: AppNotice?) { controller.mutable.value = controller.state.value.copy(notice = shown) }
        fun frames(count: Int) = repeat(count) { scene.render(frame++ * FRAME_NANOS).close() }

        private fun tagged(tag: String): Rect? = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
            .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag && it.layoutInfo.isPlaced }
            ?.let { Rect(it.positionInRoot, Size(it.size.width.toFloat(), it.size.height.toFloat())) }
        fun bannerBounds() = tagged("offline-banner")
        fun noticeBounds() = tagged("notice-toast")
        fun castToastBounds() = tagged("cast-notice-toast")

        fun castTakenOver() {
            controller.cast.attach(TakenOverTv)
            controller.cast.cast(CastTarget(PreviewData.home.rows.first().cards.first()))
            controller.cast.collapse()
            assertTrue(TakenOverTv.events.tryEmit(CastEvent.Lost(otherSender = true)))
        }

        fun problems(step: String): List<String> {
            val notice = noticeBounds() ?: return listOf("$name, $step: no notice")
            val banner = bannerBounds() ?: return listOf("$name, $step: no banner")
            val floor = layout.floor(screen)
            val line = if (layout.kind == Kind.Television) 32f else 20f
            return listOfNotNull(
                "covers the banner: $notice over $banner".takeIf { notice.overlaps(banner) },
                "leaves the page at $floor: $notice under $banner".takeIf { notice.bottom > floor + .5f || notice.top < -.5f || notice.left < -.5f || notice.right > layout.width + .5f },
                "has no room for a line of text: $notice".takeIf { notice.height < line * text.floatValue },
            ).map { "$name, $step: $it" }
        }
        fun returned(alone: Rect) = noticeBounds().let { now ->
            listOfNotNull("$name: the banner stays".takeIf { bannerBounds() != null }, "$name: the notice is at $now, not back at $alone".takeIf { now != alone })
        }

        fun count(text: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
            .count { node -> node.layoutInfo.isPlaced && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }

        fun capture(file: File) = scene.render(frame++ * FRAME_NANOS).use { image -> image.encodeToData()!!.use { file.writeBytes(it.bytes) } }

        override fun close() { scene.close(); scope.cancel() }
    }

    private fun everywhere(check: Shown.() -> List<String>) {
        val problems = layouts.flatMap { layout -> Shown(layout).use { shown ->
            layout.textSizes.flatMap { size -> listOf(Screen.Home, Screen.Details).flatMap { screen -> shown.open(screen, size); shown.check() } }
        } }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "${problems.size} problems:\n"))
    }

    @Test fun aNoticeNeverMeetsTheOfflineBanner() = everywhere {
        banner(true); frames(1)
        notices.flatMapIndexed { index, shown ->
            notice(shown); frames(1)
            problems("notice $index")
        }
    }

    @Test fun aNoticeMovesOutOfTheBannersWayAndBackWithIt() = everywhere {
        notice(notices[1]); frames(1)
        val alone = assertNotNull(noticeBounds())
        banner(true); frames(1)
        val found = problems("the banner arrives")
        banner(false); frames(1)
        found + returned(alone)
    }

    @Test fun theCastToastKeepsClearOfTheBannerToo() {
        val problems = layouts.filter { it.kind == Kind.Touch }.flatMap { layout -> Shown(layout).use { shown ->
            layout.textSizes.mapNotNull { size ->
                shown.open(Screen.Home, size); shown.banner(true); shown.castTakenOver(); shown.frames(2)
                val toast = assertNotNull(shown.castToastBounds(), "${layout.name}: no cast toast")
                val banner = assertNotNull(shown.bannerBounds(), "${layout.name}: no banner")
                "${layout.name} at text $size: $toast over $banner".takeIf { toast.overlaps(banner) }
            }
        } }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "${problems.size} problems:\n"))
    }

    @Test fun aPressThatOpensNothingAnswersInItsFrameWithoutRepeatingTheBanner() {
        for (layout in layouts.filter { it.kind == Kind.Touch }) Shown(layout).use { shown ->
            for (screen in listOf(Screen.Home, Screen.Details)) {
                shown.open(screen, 1f); shown.banner(true); shown.frames(1)
                assertEquals(1, shown.count(OFFLINE_NO_NETWORK), "${layout.name} on $screen: the banner")
                shown.controller.playTitle(PreviewData.home.rows.first().cards.first()); shown.frames(1)
                assertEquals(1, shown.count(OFFLINE_ACTION_REASON), "${layout.name} on $screen: the press is answered in its frame")
                assertEquals(1, shown.count(OFFLINE_NO_NETWORK), "${layout.name} on $screen: only the banner says it")
                assertEquals(screen, shown.controller.state.value.screen)
            }
        }
    }

    @Test fun capturesTheNoticeUnderTheBanner() {
        val dir = System.getenv("VIPTV_NOTICE_CAPTURE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        for ((name, size) in listOf("tv" to 1f, "tv" to 1.3f, "phone-390" to 1f, "phone-landscape-small" to 2f, "tablet-landscape" to 1f, "desktop-1280" to 1f))
            Shown(layouts.first { it.name == name }).use { shown ->
                for (screen in listOf(Screen.Home, Screen.Details)) {
                    shown.open(screen, size); shown.banner(true); shown.notice(notices[if (screen == Screen.Home) 0 else 3]); shown.frames(20)
                    shown.capture(File(dir, "$name-text$size-${screen.name.lowercase()}.png"))
                }
            }
        for ((name, size) in listOf("phone-390" to 1.3f, "tablet-portrait" to 1f)) Shown(layouts.first { it.name == name }).use { shown ->
            shown.open(Screen.Home, size); shown.banner(true); shown.castTakenOver(); shown.frames(20)
            shown.capture(File(dir, "$name-text$size-cast.png"))
        }
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private object TakenOverTv : CastSender {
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

    private companion object {
        val touchText = listOf(1f, 1.3f, 2f)
        const val LONG = "The downloaded copy of this episode is no longer on this device. Choose another source to download it again, or play it from your server."
    }
}
