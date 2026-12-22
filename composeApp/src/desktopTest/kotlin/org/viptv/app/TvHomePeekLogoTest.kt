package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Color
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Rule
import org.viptv.app.connection.Profile
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.engine.wire.*
import java.io.File
import kotlin.math.abs
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@org.viptv.app.guardrails.TestTimeout(240)
class TvHomePeekLogoTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun continueFirstAt2x() = assertPeek(Surfaces.tv, continueFirst = true)
    @Test fun continueSecondAt2x() = assertPeek(Surfaces.tv, continueFirst = false)
    @Test fun continueFirstAt1x() = assertPeek(tv1x, continueFirst = true)
    @Test fun continueSecondAt1x() = assertPeek(tv1x, continueFirst = false)

    private val tv1x = TestSurface("tv-1x", 1920, 1080, 1f, FormFactor.Television)
    private val logo by lazy { png("peek-logo", 600, 200) { canvas -> canvas.drawRect(Rect(40f, 40f, 560f, 160f), Paint().apply { color = MAGENTA }) } }
    private val art by lazy { png("peek-art", 1280, 720) { canvas ->
        for (y in 0 until 720 step 8) canvas.drawRect(Rect(0f, y.toFloat(), 1280f, y + 8f), Paint().apply { color = Color.makeRGB(30 + y / 12, 60 + y / 16, 110) })
    } }

    private fun png(name: String, w: Int, h: Int, draw: (org.jetbrains.skia.Canvas) -> Unit): String {
        val file = File.createTempFile(name, ".png").apply { deleteOnExit() }
        Surface.makeRasterN32Premul(w, h).use { surface ->
            draw(surface.canvas)
            surface.makeImageSnapshot().use { file.writeBytes(it.encodeToData()!!.bytes) }
        }
        return file.toURI().toString()
    }

    private fun card(id: String, title: String, withLogo: Boolean) =
        Card(MediaIdentity(id, "movie", emptyList()), provider_id = "fixture", title = title, badges = emptyList(),
            poster = art, landscape = art, logo = if (withLogo) logo else null)

    private fun assertPeek(surface: TestSurface, continueFirst: Boolean) = runBlocking {
        val continueRow = HomeRow(id = "continue", title = "Continue Watching", provider_id = "fixture", state = RowState.READY,
            cards = (1..6).map { card("c$it", "Resume $it", withLogo = true) })
        val popular = HomeRow(id = "popular", title = "Popular", provider_id = "fixture", state = RowState.READY,
            cards = (1..8).map { card("p$it", "Popular $it", withLogo = true) })
        val hero = card("hero", "Hero title", withLogo = false)
        val rows = if (continueFirst) listOf(continueRow, popular) else listOf(popular, continueRow)
        val snapshot = HomeSnapshot(Scope("server", "owner", "12", 1), 1, hero = hero, featured = listOf(hero), rows = rows, complete = true)
        var back: (() -> Unit)? = null
        var focusManager: androidx.compose.ui.focus.FocusManager? = null
        var frame = 0L
        val scene = surface.scene(deterministicImages) { surface.Themed {
            focusManager = androidx.compose.ui.platform.LocalFocusManager.current
            TvHomeScreen(snapshot, open = {}, play = {}, retry = {}, navigate = {}, profile = Profile("12", "Parent", null), busy = false,
                backChanged = { back = it })
        } }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        fun advance(millis: Int) = repeat(millis / 100) { frame += 6; scene.render(frame * FRAME_NANOS).close() }
        val peekTop = (824f * surface.height / 1080f).toInt()
        fun logoPixels(state: String, from: Int = peekTop): Int {
            val image = scene.render(++frame * FRAME_NANOS)
            System.getenv("VIPTV_PEEK_CAPTURE")?.let { dir ->
                File(dir, surface.name).apply { mkdirs() }.resolve("${if (continueFirst) "continue-first" else "continue-second"}-$state.png")
                    .writeBytes(requireNotNull(image.encodeToData()).bytes)
            }
            val bitmap = Bitmap.makeFromImage(image)
            var count = 0
            for (y in from until surface.height) for (x in 0 until surface.width) {
                val c = bitmap.getColor(x, y)
                if (Color.getR(c) > 200 && Color.getG(c) < 70 && Color.getB(c) > 200) count++
            }
            image.close()
            return count
        }
        try {
            frame = scene.awaitRender(from = frame, what = "the hero and first shelf") {
                nodes().any { "Hero title" in texts(it) } && nodes().any { rows.first().title in texts(it) }
            }
            advance(1500)
            val shelfTitle = nodes().first { rows.first().title in texts(it) && it.config.getOrNull(SemanticsProperties.Text) != null }.boundsInRoot
            assertTrue(abs(shelfTitle.top - peekTop) <= 2f, "The first shelf must still peek in at y=824 of 1080, got top=${shelfTitle.top} for $peekTop")
            assertEquals(0, logoPixels("hero"), "No shelf logo may show in the hero peek band")

            val first = nodes().first { rows.first().cards.first().title in texts(it) && it.config.contains(SemanticsActions.RequestFocus) }
            assertTrue(first.config[SemanticsActions.RequestFocus].action?.invoke() == true)
            advance(800)
            if (!continueFirst) {
                val consumed = scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp))
                if (!consumed) requireNotNull(focusManager).moveFocus(androidx.compose.ui.focus.FocusDirection.Down)
                advance(800)
            }
            if (!continueFirst) assertTrue(nodes().any { node -> node.config.getOrNull(SemanticsProperties.Focused) == true && texts(node).any { it.contains("Resume 1") } },
                "Down from the first shelf must focus Continue Watching")
            assertTrue(logoPixels("browsing", from = surface.height / 2) > 500, "Continue Watching logos must fade in once the shelves are browsed")

            requireNotNull(back) { "Browsing must register a Back handler" }.invoke()
            advance(800)
            assertEquals(0, logoPixels("returned"), "Returning to the hero must hide the peek logos again")
            val returned = nodes().first { rows.first().title in texts(it) && it.config.getOrNull(SemanticsProperties.Text) != null }.boundsInRoot
            assertTrue(abs(returned.top - peekTop) <= 2f, "The hero peek must return to y=824 of 1080, got top=${returned.top}")
        } finally { scene.close() }
    }

    private companion object {
        val MAGENTA = Color.makeRGB(255, 0, 255)
        const val FRAME_NANOS = 16_666_667L
    }
}
