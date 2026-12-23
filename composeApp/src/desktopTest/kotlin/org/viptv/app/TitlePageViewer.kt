package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.viptv.app.connection.LocalConnection
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.navigateBack
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import kotlin.test.fail
import kotlin.time.TimeSource

internal class TitlePageLayout(val name: String, val width: Int, val height: Int, val television: Boolean = false,
    val browser: Boolean = false, val desktop: Boolean = false)

internal val titlePageLayouts = listOf(
    TitlePageLayout("phone", 390, 844),
    TitlePageLayout("tablet", 1280, 800),
    TitlePageLayout("desktop", 1280, 800, desktop = true),
    TitlePageLayout("browser", 1280, 800, browser = true),
    TitlePageLayout("tv", 1920, 1080, television = true),
)

internal fun testSeries(id: String, title: String) =
    Card(MediaIdentity(id, "series", emptyList()), provider_id = "addon:1", title = title, badges = emptyList())

internal fun testSeason(title: Card, season: Long, episodes: Long, progress: Map<Long, Double> = emptyMap()) = (1L..episodes).map { number ->
    title.copy(identity = MediaIdentity("${title.identity.id}:$season:$number", "series", emptyList(), EpisodeCoordinates("aired", season, number)),
        parent_identity = title.identity, title = "${title.title} $season-$number", progress = progress[number])
}

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, DelicateCoilApi::class)
internal class TitlePageViewer(private val layout: TitlePageLayout, images: DeterministicImageLoaderRule,
    private val loaded: (Card) -> DetailSnapshot) : AutoCloseable {
    init { requireUiThread() }

    private val clock = StandardTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + clock)
    private val fixture = LocalSetupFixture()
    private val registry = SaveableStateRegistry(null) { true }
    val controller = ApplicationController(scope, fixture.store).also {
        it.local = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int) = loaded(card)
            override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int) = loaded(card)
        }
        it.mutable.value = ApplicationState(screen = Screen.Library, selectedProfile = PreviewData.profile.id, profiles = PreviewData.profiles,
            home = PreviewData.home, localMode = true)
    }
    val state get() = controller.state.value
    private var previousLoader: ImageLoader? = null
    private var appLoader: ImageLoader? = null
    private var focusManager: FocusManager? = null
    private var frame = 0L
    private val scene = ImageComposeScene(layout.width, layout.height, Density(1f)) {
        val context = LocalPlatformContext.current
        remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
        CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
            App(television = layout.television, browser = layout.browser, desktopChrome = layout.desktop,
                providedController = controller, manageControllerLifecycle = false)
        }
        focusManager = LocalFocusManager.current
        appLoader = SingletonImageLoader.get(context)
    }

    private fun nodes(): List<SemanticsNode> {
        fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        return scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    }
    private fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    private fun shownTexts() = nodes().flatMap(::texts)
    private fun control(label: String) = nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && label in texts(it) }
    private fun seasons(title: Card) = shownTexts()
        .mapNotNull { Regex("""${title.title} (\d)-\d+""").find(it)?.groupValues?.get(1)?.toLong() }.toSet()

    private fun step() {
        clock.scheduler.runCurrent()
        scene.render(frame++ * FRAME_NANOS).close()
    }
    fun until(what: String, condition: () -> Boolean) {
        val deadline = TimeSource.Monotonic.markNow() + WAIT_TIMEOUT
        while (true) {
            step()
            if (condition()) return
            if (deadline.hasPassedNow()) fail("${layout.name}: timed out waiting for $what: ${shownTexts()}")
        }
    }
    private fun <T : Any> steady(what: String, read: () -> T?): T {
        var kept = 0
        var last: T? = null
        until(what) {
            val now = read()
            kept = if (now != null && now == last) kept + 1 else 0
            last = now
            kept == STEADY_FRAMES
        }
        return last!!
    }
    fun click(label: String) {
        frame = scene.clickWhenReady(what = "${layout.name}: a clickable '$label'", from = frame) {
            clock.scheduler.runCurrent()
            control(label)
        }
    }

    fun act(action: ApplicationController.() -> Unit) { controller.action(); clock.scheduler.runCurrent() }
    fun leave(title: Card, fade: Boolean = true) {
        act { navigateBack() }
        if (fade) until("${title.title} to leave the screen") { state.screen == Screen.Library && shownTexts().none { title.title in it } }
    }
    fun shownSeason(title: Card): Long = steady("the episodes of ${title.title}") { seasons(title).singleOrNull() }
    fun pick(title: Card, season: Long) {
        val from = shownSeason(title)
        if (control("Season $season") == null) click("Season $from")
        click("Season $season")
        until("season $season of ${title.title}") { seasons(title) == setOf(season) }
    }
    fun showsRelated(card: Card): Boolean { steady("a still page") { shownTexts() }; return shownTexts().any { card.title in it } }
    fun showsNow(card: Card): Boolean = shownTexts().any { card.title in it }
    fun firstFrames(count: Int = 2, shows: () -> Boolean): List<Boolean> = (1..count).map { step(); shows() }

    private fun lists(vertical: Boolean): List<SemanticsNode> {
        val axis = if (vertical) SemanticsProperties.VerticalScrollAxisRange else SemanticsProperties.HorizontalScrollAxisRange
        return nodes().filter { it.config.contains(SemanticsActions.ScrollBy) && it.config.getOrNull(axis)?.let { range -> range.maxValue() > 0f } == true }
    }
    private fun positions(vertical: Boolean): List<Int> {
        val axis = if (vertical) SemanticsProperties.VerticalScrollAxisRange else SemanticsProperties.HorizontalScrollAxisRange
        return lists(vertical).map { it.config[axis].value().toInt() }
    }
    fun pagePosition(): List<Int> = steady("a still page") { positions(vertical = true) }
    fun rowPosition(): List<Int> = steady("a still row") { positions(vertical = false) }
    fun scrollPage(by: Float) = scroll(vertical = true, by)
    fun scrollRow(by: Float) = scroll(vertical = false, by)
    private fun scroll(vertical: Boolean, by: Float) {
        until("a list that scrolls") { lists(vertical).isNotEmpty() }
        val before = if (vertical) pagePosition() else rowPosition()
        lists(vertical).forEach { it.config[SemanticsActions.ScrollBy].action!!.invoke(if (vertical) 0f else by, if (vertical) by else 0f) }
        until("the list to move") { positions(vertical) != before }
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
        if (!consumed && direction != null) checkNotNull(focusManager).moveFocus(direction)
        repeat(6) { step() }
    }
    fun focused(): String = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.joinToString { texts(it).joinToString(" ") }
    fun steadyFocus(): String = steady("a focused control") { focused().ifBlank { null } }

    fun savedTitlePages(): Int {
        fun count(value: Any?): Int = when (value) {
            is Map<*, *> -> value.entries.sumOf { (key, inner) -> (if (key.toString().startsWith(TITLE_PAGE)) 1 else 0) + count(inner) }
            is Iterable<*> -> value.sumOf(::count)
            else -> 0
        }
        steady("a still page") { shownTexts() }
        return count(registry.performSave())
    }

    fun render(file: File) {
        steady("a still page") { shownTexts() }
        file.parentFile.mkdirs()
        scene.render(frame++ * FRAME_NANOS).use { image -> file.writeBytes(checkNotNull(image.encodeToData()).bytes) }
    }

    override fun close() {
        scene.close(); scope.cancel(); fixture.close(controller)
        appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
    }

    private companion object {
        const val STEADY_FRAMES = 20
        const val TITLE_PAGE = "title:"
    }
}
