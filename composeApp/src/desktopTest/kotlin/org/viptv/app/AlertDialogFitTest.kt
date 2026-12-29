@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.TextButton
import org.viptv.app.guardrails.TestTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class AlertDialogFitTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    class Dialog(val name: String, val title: String?, val textScrolls: Boolean, val body: (@Composable () -> Unit)?) {
        constructor(name: String, title: String?, body: (@Composable () -> Unit)?) : this(name, title, false, body)
        override fun toString() = name
    }

    private val longTitle = "Remove this profile and everything it has saved?"
    private val rows: @Composable () -> Unit = { repeat(30) { Text("Choice ${it + 1}") } }
    private val longText: @Composable () -> Unit = { Text((1..60).joinToString(" ") { "sentence $it ends here." }) }
    private val scrollsItself: @Composable () -> Unit = { Column(Modifier.verticalScroll(rememberScrollState())) { rows() } }
    private val scrollsInAPart: @Composable () -> Unit = { Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) { rows() } }

    private val tooTall = listOf(
        Dialog("a long title over a short text", longTitle) { Text("Your watch history goes too.") },
        Dialog("a long title over a long text", longTitle, longText),
        Dialog("a long title over a list that scrolls itself", longTitle, scrollsItself),
        Dialog("a long title over a list that scrolls in a part of it", longTitle, scrollsInAPart),
        Dialog("a long title over a list that says it scrolls", longTitle, true, scrollsInAPart))

    private val scrolling = listOf(
        Dialog("a long text", "Remove?", longText),
        Dialog("a list that scrolls itself", "Remove?", scrollsItself),
        Dialog("a list that scrolls in a part of it", "Remove?", scrollsInAPart),
        Dialog("a list that says it scrolls", "Remove?", true, scrollsInAPart))

    private val atNormalText = listOf(Surfaces.phone, Surfaces.phoneFractional, Surfaces.desktop1280,
        TestSurface("phone-landscape-small", 568, 320, 2f, FormFactor.Touch)).flatMap { surface ->
        listOf(Dialog("a title and a text", "Clear history?") { Text("This can’t be undone.") },
            Dialog("a long title and a short text", longTitle) { Text("Your watch history goes too.") },
            Dialog("a title and a field", "Name") { Column { OutlinedTextField("Family", {}, label = { Text("Name") }); Text("Up to 20 letters") } },
            Dialog("a title and a list that scrolls itself", "Quality", scrollsItself),
            Dialog("a title and a list that scrolls in a part of it", "Quality", scrollsInAPart),
            Dialog("a title and a list that says it scrolls", "Quality", true, scrollsInAPart),
            Dialog("a title alone", "Clear history?", null),
            Dialog("a text alone", null) { Text("This can’t be undone.") }).map { SurfaceDialog(surface, it) }
    }

    class SurfaceDialog(val surface: TestSurface, val dialog: Dialog) {
        override fun toString() = "$dialog on $surface"
    }

    private class Shown(val scene: ImageComposeScene, val surface: TestSurface) {
        private var frame = 0
        fun frames(count: Int = 12) = repeat(count) { scene.renderFrame(frame++ * 16_000_000L) }
        fun pixels() = scene.render(frame++ * 16_000_000L).use { it.toComposeImageBitmap().toPixelMap().buffer }
        fun nodes(root: (SemanticsOwner) -> SemanticsNode = { it.unmergedRootSemanticsNode }): List<SemanticsNode> {
            fun all(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::all)
            return scene.semanticsOwners.flatMap { all(root(it)) }
        }
        fun texts() = nodes().filter { it.config.getOrNull(SemanticsProperties.Text) != null }
        fun text(start: String) = texts().first { it.config[SemanticsProperties.Text].first().text.startsWith(start) }
        fun button(label: String): Rect = nodes { it.rootSemanticsNode }.first { node ->
            node.config.getOrNull(SemanticsActions.OnClick) != null && node.config.getOrNull(SemanticsProperties.Text)?.first()?.text == label
        }.boundsInRoot
        fun body() = texts().filter { node -> node.config[SemanticsProperties.Text].first().text !in setOf("Cancel", "Remove") }
        fun toTheEnd() {
            val x = body().last().let { it.positionInRoot.x + it.size.width / 2f }
            do {
                val before = texts().map { it.positionInRoot }
                repeat(4) {
                    scene.sendPointerEvent(PointerEventType.Scroll, Offset(x, button("Cancel").top - surface.px(48)),
                        scrollDelta = Offset(0f, 10f), timeMillis = frame * 16L)
                    frames()
                }
            } while (before != texts().map { it.positionInRoot })
        }
    }

    private fun shown(surface: TestSurface, content: @Composable () -> Unit, check: Shown.() -> Unit) {
        val scene = surface.scene(deterministicImages) { surface.Themed(content) }
        try { Shown(scene, surface).apply { frames(40); check() } } finally { scene.close() }
    }

    @Composable private fun Ours(dialog: Dialog) = InputAlertDialog({}, { TextButton({}) { Text("Remove") } },
        dismissButton = { TextButton({}) { Text("Cancel") } }, title = dialog.title?.let { { Text(it) } }, text = dialog.body, textScrolls = dialog.textScrolls)

    @Composable private fun Plain(dialog: Dialog) = AlertDialog({}, { TextButton({}) { Text("Remove") } },
        dismissButton = { TextButton({}) { Text("Cancel") } }, title = dialog.title?.let { { Text(it) } }, text = dialog.body)

    private fun SemanticsNode.topShows() = boundsInRoot.height > 0f && boundsInRoot.top <= positionInRoot.y + 1f
    private fun SemanticsNode.bottomShows() = boundsInRoot.height > 0f && boundsInRoot.bottom >= positionInRoot.y + size.height - 1f &&
        mutableListOf<TextLayoutResult>().also { config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()
            .let { it.getLineBottom(it.lineCount - 1) <= size.height + 1f }

    @Test @Each("tooTall") fun everythingIsInReachAndTheButtonsStayPut(dialog: Dialog) =
        shown(Surfaces.phoneLandscapeSmallLargeFont, { Ours(dialog) }) {
            val buttons = listOf("Cancel", "Remove").associateWith { button(it) }
            for ((label, at) in buttons) {
                assertTrue(at.top >= 0f && at.bottom <= surface.height && at.height >= surface.px(48), "$label is at $at")
            }
            assertTrue(text(longTitle).topShows(), "the title starts in view")
            toTheEnd()
            val last = body().last()
            assertTrue(last.bottomShows(), "the end of ${last.config[SemanticsProperties.Text]} is at ${last.positionInRoot}, ${last.size}, shown ${last.boundsInRoot}")
            assertTrue(last.boundsInRoot.bottom <= buttons.values.minOf { it.top }, "the end is above the buttons")
            assertEquals(buttons, listOf("Cancel", "Remove").associateWith { button(it) }, "the buttons")
        }

    @Test fun aLowDialogShowsWhereTheTextBelowItsTitleStarts() =
        shown(Surfaces.phoneLandscapeSmallLargeFont, { Ours(Dialog("sign out", "Sign out of VIPTV on this phone?", longText)) }) {
            val (title, start) = body()
            assertTrue(title.topShows() && title.bottomShows(), "the whole title shows, ${title.boundsInRoot}")
            assertTrue(start.topShows() && start.boundsInRoot.height >= surface.px(40), "a line of the text shows, ${start.boundsInRoot}")
        }

    @Test fun aListThatSaysItScrollsIsTheOnlyPartWithRoomToScroll() =
        shown(TestSurface("phone-landscape-small", 568, 320, 2f, FormFactor.Touch), { Ours(Dialog("quality", "Quality", true, scrollsInAPart)) }) {
            val rooms = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke() }
            assertEquals(1, rooms.count { it > 0f }, "$rooms")
        }

    @Test @Each("scrolling") fun aTitleWithRoomBelowItStaysWhileTheRestScrolls(dialog: Dialog) =
        shown(TestSurface("phone-landscape-small", 568, 320, 2f, FormFactor.Touch), { Ours(dialog) }) {
            val title = text("Remove?").boundsInRoot
            toTheEnd()
            assertEquals(title, text("Remove?").boundsInRoot, "the title")
            val last = body().last()
            assertTrue(last.bottomShows(), "the end of the text is at ${last.positionInRoot}, ${last.size}, shown ${last.boundsInRoot}")
        }

    @Test @Each("atNormalText") fun normalTextLooksLikeAPlainDialog(case: SurfaceDialog) {
        lateinit var plain: IntArray
        shown(case.surface, { Plain(case.dialog) }) { plain = pixels() }
        shown(case.surface, { Ours(case.dialog) }) { assertTrue(plain.contentEquals(pixels()), "$case") }
    }
}
