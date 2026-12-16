package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.request.Options
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.connection.Profile
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, DelicateCoilApi::class)
class TvHomeNavbarReachTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    private fun text(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
            .ifBlank { node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty() }
    private fun focused(scene: ImageComposeScene) = nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
    private var focusManager: androidx.compose.ui.focus.FocusManager? = null

    private fun press(scene: ImageComposeScene, key: Key) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        if (!consumed) requireNotNull(focusManager).moveFocus(FocusDirection.Up)
    }

    private fun card(id: String, title: String, art: String? = null) =
        Card(MediaIdentity(id, "movie", emptyList()), provider_id = "fixture", title = title, badges = emptyList(), poster = art, landscape = art,
            logo = art?.let { "https://images.metahub.space/logo/medium/tt0000001/img" })
    private val continueRow = HomeRow(id = "continue", title = "Continue Watching", provider_id = "fixture", state = RowState.READY,
        cards = (1..6).map { card("c$it", "Resume $it") })
    private val popular = HomeRow(id = "popular", title = "Popular", provider_id = "fixture", state = RowState.READY,
        cards = (1..6).map { card("p$it", "Popular $it") })
    private val heroArt = "https://images.metahub.space/background/medium/tt0000001/img"
    private val scope = Scope("server", "owner", "12", 1)

    private fun home(hero: Card?, complete: Boolean = true) =
        HomeSnapshot(scope, 1, hero = hero, featured = listOfNotNull(hero), rows = listOf(continueRow, popular), complete = complete)

    @Test fun noHeroItem() = assertNavbarReachable(home(hero = null))
    @Test fun heroStillLoading() = assertNavbarReachable(home(hero = null, complete = false))
    @Test fun heroArtworkFailed() = assertNavbarReachable(home(card("hero", "Hero title", heroArt)))
    @Test fun heroArtworkNeverArrives() {
        SingletonImageLoader.setUnsafe { context ->
            ImageLoader.Builder(context)
                .coroutineContext(Dispatchers.Unconfined)
                .components { add(Fetcher.Factory<coil3.Uri> { _, _, _ -> Fetcher { awaitCancellation() } }) }
                .build()
        }
        assertNavbarReachable(home(card("hero", "Hero title", heroArt)))
    }

    private fun assertNavbarReachable(snapshot: HomeSnapshot) = onEdt {
        var frame = 0L
        val scene = ImageComposeScene(1920, 1080, Density(1f)) { ViptvTheme(true) {
            focusManager = androidx.compose.ui.platform.LocalFocusManager.current
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                TvHomeScreen(snapshot, open = {}, play = {}, retry = {}, navigate = {}, profile = Profile("12", "Parent", null), busy = false)
            }
        } }
        fun render(n: Int = 6) = repeat(n) { scene.renderSettlingFrame(frame++ * 16_666_667L, it, n) }
        suspend fun settle(what: String, condition: () -> Boolean) { repeat(4) { render(10) }; frame = scene.awaitRender(from = frame, what = what, condition = condition) }
        fun focusedText() = focused(scene)?.let(::text)
        try {
            settle("Resume 1 on screen") { nodes(scene).any { text(it).contains("Resume 1") && it.config.contains(SemanticsActions.RequestFocus) } }
            snapshot.hero?.let { hero -> render(30); assertTitleDrawn(scene, frame++, hero.title) }
            val resume = nodes(scene).first { text(it).contains("Resume 1") && it.config.contains(SemanticsActions.RequestFocus) }
            assertTrue(resume.config[SemanticsActions.RequestFocus].action?.invoke() == true, "Resume 1 must take focus")
            settle("focus on Resume 1") { focusedText()?.contains("Resume 1") == true }
            val visited = mutableListOf<String?>()
            repeat(4) {
                if (focusedText() in navbar) return@repeat
                press(scene, Key.DirectionUp)
                repeat(6) { render(10) }
                visited += focusedText()
            }
            assertTrue(focusedText() in navbar, "Up from Continue Watching must reach the navbar; focus went through $visited")
        } finally { scene.close() }
    }

    private fun assertTitleDrawn(scene: ImageComposeScene, frame: Long, title: String) {
        val image = scene.render(frame * 16_666_667L)
        System.getenv("VIPTV_NAVBAR_CAPTURE")?.let { java.io.File(it).apply { mkdirs() }.resolve("hero-$frame.png").writeBytes(requireNotNull(image.encodeToData()).bytes) }
        val node = nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == title } == true }
            ?: fail("The hero has no '$title' text while its logo is missing")
        val bitmap = org.jetbrains.skia.Bitmap.makeFromImage(image)
        val box = node.boundsInRoot
        var bright = 0
        for (x in box.left.toInt() until box.right.toInt()) for (y in box.top.toInt() until box.bottom.toInt()) {
            val c = bitmap.getColor(x, y)
            if ((c shr 16 and 0xff) > 200 && (c shr 8 and 0xff) > 200 && (c and 0xff) > 200) bright++
        }
        assertTrue(bright > 200, "The hero title '$title' must be drawn while its logo is loading or failed; $bright bright pixels")
        val play = nodes(scene).firstOrNull { text(it) == "Play" }?.boundsInRoot ?: fail("The hero has no Play action")
        assertTrue(play.width > 0f && play.top >= 0f && play.bottom <= 1080f, "The hero's Play action must sit on screen, got $play")
    }

    private val navbar = setOf("Search", "Home", "Movies", "Series", "Live", "Calendar", "My List")
}
