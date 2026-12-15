@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.Bitmap
import org.viptv.app.cast.CastNoticeToast
import org.viptv.app.components.*
import org.viptv.app.state.AppNotice
import org.viptv.app.state.NoticeAction
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.junit.Rule
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

class NoticeToastTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    private fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")
    private fun texts(scene: ImageComposeScene) = nodes(scene).map(::label)
    private fun clickable(scene: ImageComposeScene, text: String) = nodes(scene).firstOrNull {
        it.config.contains(SemanticsActions.OnClick) && label(it).contains(text)
    }
    private fun tap(scene: ImageComposeScene, text: String) =
        assertTrue(requireNotNull(clickable(scene, text)) { "$text is not on screen" }
            .config[SemanticsActions.OnClick].action?.invoke() == true)
    private fun frames(scene: ImageComposeScene, count: Int = 10, from: Long = 0L): Long {
        repeat(count) { scene.render((from + it) * 16_666_667L).close() }
        return from + count
    }

    private fun notice(action: NoticeAction? = null) = AppNotice(
        if (action == null) "Added to My List" else "Removed from My List", action, serial = 1L)

    private fun scene(width: Int, height: Int, television: Boolean = false, content: @Composable () -> Unit) =
        ImageComposeScene(width, height, Density(1f)) { ViptvTheme(television) {
            Box(Modifier.fillMaxSize().background(Palette.background)) { content() }
        } }

    @Test fun thePhoneNoticeSitsAboveTheNavWithItsUndo() {
        var undone = 0
        val shown = scene(390, 844) {
            NoticeToast(notice(NoticeAction.Undo), television = false, phone = true, aboveNav = true,
                undo = { undone++ }, dismiss = {})
        }
        try {
            frames(shown)
            assertTrue(texts(shown).any { it.contains("Removed from My List") })
            assertTrue(texts(shown).any { it.contains("Undo") }, "the action sits on the notice's own line")
            tap(shown, "Undo")
            assertEquals(1, undone)
        } finally { shown.close() }
    }

    @Test fun aConfirmationCarriesNoAction() {
        val shown = scene(1280, 900) {
            NoticeToast(notice(), television = false, phone = false, aboveNav = false, undo = {}, dismiss = {})
        }
        try {
            frames(shown)
            assertTrue(texts(shown).any { it.contains("Added to My List") })
            assertNull(clickable(shown, "Undo"), "a notice with nothing to undo shows text only")
        } finally { shown.close() }
    }

    private fun tagged(scene: ImageComposeScene, tag: String) =
        requireNotNull(nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }) {
            "missing testTag=$tag"
        }

    private fun dominantColor(scene: ImageComposeScene, node: SemanticsNode, frame: Long = 10L): Int {
        val bitmap = scene.render(frame * 16_666_667L).use { Bitmap.makeFromImage(it) }
        val b = node.boundsInRoot
        val x0 = (b.left + 8f).toInt().coerceAtLeast(0)
        val x1 = (b.right - 8f).toInt().coerceAtMost(bitmap.width - 1)
        val y0 = (b.top + 4f).toInt().coerceAtLeast(0)
        val y1 = (b.bottom - 4f).toInt().coerceAtMost(bitmap.height - 1)
        val counts = HashMap<Int, Int>()
        for (y in y0..y1) for (x in x0..x1) {
            val c = bitmap.getColor(x, y)
            counts[c] = (counts[c] ?: 0) + 1
        }
        return counts.maxBy { it.value }.key
    }

    @Test fun theNoticeDismissesItselfOnItsOwnClock() {
        var dismissed = 0
        val shown = scene(1280, 900) {
            NoticeToast(notice(NoticeAction.Undo), television = false, phone = false, aboveNav = false,
                undo = {}, dismiss = { dismissed++ }, durationMillis = 400)
        }
        try {
            val frame = frames(shown, 20)
            val held = TimeSource.Monotonic.markNow() + 800.milliseconds
            while (!held.hasPassedNow()) { shown.render((frame - 1) * 16_666_667L).close(); Thread.yield() }
            assertEquals(0, dismissed, "the toast counts the scene's frames, not the wall clock")
            shown.renderUntil(from = frame, what = "the notice's own clock to run out") { dismissed == 1 }
            assertEquals(1, dismissed, "the toast dismisses itself once its clock is up")
        } finally { shown.close() }
    }

    @Test fun themeSnackbarDefaultsUseDarkSurfaceColors() {
        var inverseSurface: Color? = null
        var inverseOnSurface: Color? = null
        var inversePrimary: Color? = null
        var snackbarContainer: Color? = null
        var snackbarContent: Color? = null
        var snackbarAction: Color? = null
        var accent: Color? = null
        val shown = scene(960, 640) {
            inverseSurface = MaterialTheme.colorScheme.inverseSurface
            inverseOnSurface = MaterialTheme.colorScheme.inverseOnSurface
            inversePrimary = MaterialTheme.colorScheme.inversePrimary
            snackbarContainer = SnackbarDefaults.color
            snackbarContent = SnackbarDefaults.contentColor
            snackbarAction = SnackbarDefaults.actionContentColor
            accent = Palette.accent
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                Snackbar(Modifier.testTag("default-snackbar")) { Text("Saved") }
            }
        }
        try {
            frames(shown)
            assertEquals(Palette.surface3, inverseSurface, "inverseSurface must be dark VIPTV surface")
            assertEquals(Palette.text, inverseOnSurface, "inverseOnSurface must be light VIPTV text")
            assertEquals(accent, inversePrimary, "inversePrimary must use dark-compatible VIPTV accent")
            assertEquals(Palette.surface3, snackbarContainer)
            assertEquals(Palette.text, snackbarContent)
            assertEquals(accent, snackbarAction)
            val rendered = dominantColor(shown, tagged(shown, "default-snackbar"))
            assertEquals(Palette.surface3.toArgb(), rendered, "default Material3 Snackbar must render dark")
            assertTrue(Color(rendered).luminance() < 0.1f, "default Material3 Snackbar container must be dark")
        } finally { shown.close() }
    }

    @Test fun allToastVariantsRenderWithDarkSurface() {
        val cases = listOf(
            Triple(1280, 900, Triple(false, false, false)), // desktop
            Triple(390, 844, Triple(false, true, true)),    // phone
            Triple(1920, 1080, Triple(true, false, false)), // TV
        )
        for ((w, h, flags) in cases) {
            val (tv, phone, aboveNav) = flags
            val shown = scene(w, h, television = tv) {
                NoticeToast(notice(NoticeAction.Undo), television = tv, phone = phone, aboveNav = aboveNav,
                    undo = {}, dismiss = {})
            }
            try {
                frames(shown)
                val bg = dominantColor(shown, tagged(shown, "notice-toast"))
                assertEquals(Palette.surface3.toArgb(), bg, "NoticeToast(tv=$tv, phone=$phone) must use dark Palette.surface3")
                assertTrue(Color(bg).luminance() < 0.1f)
            } finally { shown.close() }
        }

        val castScene = scene(960, 640) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                CastNoticeToast("Casting to Living Room TV")
            }
        }
        try {
            frames(castScene)
            val bg = dominantColor(castScene, tagged(castScene, "cast-notice-toast"))
            assertEquals(Palette.surface3.toArgb(), bg, "CastNoticeToast must use dark Palette.surface3")
            assertTrue(Color(bg).luminance() < 0.1f)
        } finally { castScene.close() }
    }
}
