@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import org.jetbrains.skia.Bitmap
import org.viptv.app.components.LocalMarqueeWait
import org.viptv.app.components.READS_IN_FULL
import org.viptv.app.components.frameDelay
import org.viptv.app.components.TruncationReasonKey
import org.viptv.app.theme.LocalTvTextScale

internal class TvPage(val name: String, val open: List<String> = emptyList(), val content: @Composable (TestSurface) -> Unit) {
    override fun toString() = name
}

internal object TvPages {
    val catalog get() = PageCatalog.on(Surfaces.tv).map { TvPage(it.name, content = it.content) }
    val cards get() = TvCardPages.all.map { page -> TvPage("cards-${page.name}") { surface -> surface.Themed { page.content(false) } } }
    val browsing get() = (TvStatePages.shell + TvStatePages.lists).map(::state)
    val watching get() = (TvStatePages.live + TvStatePages.player).map(::state)
    val updateSteps get() = TvUpdateStep.entries.map { step -> TvPage(step.page) { step.Page() } }
    val setup get() = (TvStatePages.settings + TvStatePages.entry).map(::state) + updateSteps

    fun state(state: TvStatePage) = TvPage(state.name, state.open) { surface ->
        surface.Themed { Box(Modifier.fillMaxSize()) { state.content(this, surface.widthDp / 1920f) } }
    }
}

internal class PlacedControl(val what: String, val box: Rect)

internal class TvPageScene(images: DeterministicImageLoaderRule, private val surface: TestSurface, private val page: TvPage) : AutoCloseable {
    val name get() = page.name
    val screen get() = Rect(0f, 0f, surface.width.toFloat(), height * surface.density)
    private var frame = 0L
    private var height by mutableStateOf(surface.heightDp)
    private val scene: ImageComposeScene = uiScene(surface.width, surface.height, Density(surface.density, surface.fontScale)) {
        CompositionLocalProvider(LocalTvTextScale provides surface.tvTextScale, LocalMarqueeWait provides ::frameDelay) {
            Box(Modifier.fillMaxWidth().height(height.dp)) { page.content(surface) }
        }
    }

    init {
        requireUiThread()
        runCatching {
            settle()
            page.open.forEach { label ->
                frame = scene.clickWhenReady("'$label' on ${page.name}", from = frame) { find(label) }
                settle()
            }
        }.onFailure { scene.close(); throw it }
    }

    fun settle() {
        for (step in listOf(0L, 1L, SETTLE_FRAMES / 2, SETTLE_FRAMES / 2)) { frame += step; scene.renderFrame(frame * FRAME_NANOS) }
        var boxes = placed().mapValues { it.value.box }
        for (pass in 1..SETTLE_PASSES) {
            scene.renderFrame(++frame * FRAME_NANOS)
            val before = boxes
            boxes = placed().mapValues { it.value.box }
            if (boxes == before) break
        }
        frame += SETTLE_FRAMES / 2
        scene.renderFrame(frame * FRAME_NANOS)
    }

    fun control(label: String): SemanticsNode = checkNotNull(find(label)) { "no control '$label'" }

    private fun find(label: String) = scene.semanticsNodes().lastOrNull {
        it.config.contains(SemanticsActions.OnClick) && it.semanticsLabel().startsWith(label)
    }

    fun layers(): List<List<SemanticsNode>> = scene.semanticsOwners.map { flatten(it.unmergedRootSemanticsNode) }

    fun nodes(): List<SemanticsNode> = layers().flatten()

    fun controls(): List<SemanticsNode> = nodes().filter { it.isShown() && it.isControl() }

    // RequestFocus also answers on a page under an open menu, where the remote can't go.
    fun reachable(): List<SemanticsNode> = layers().drop(windowWithTheFocus().coerceAtLeast(0)).flatten()
        .filter { it.layoutInfo.isPlaced && it.size.width > 0 && it.size.height > 0 && it.isControl() }

    fun windowWithTheFocus(): Int = focusedInEachWindow().indexOfLast { it != null }

    fun focusedInEachWindow(): List<String?> = layers().map { window ->
        window.firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let { "'${it.label()}' #${it.id}" }
    }

    fun press(key: Key) {
        listOf(KeyEventType.KeyDown, KeyEventType.KeyUp).forEach { scene.sendKeyEvent(KeyEvent(key, it)) }
        settle()
    }

    fun focus(node: SemanticsNode): Boolean {
        val taken = node.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke() == true
        if (taken) settle()
        return taken
    }

    fun resize(heightDp: Int) { height = heightDp; settle() }

    fun capture(name: String, directoryVariable: String) = scene.capture(directoryVariable, surface, name, ++frame * FRAME_NANOS)

    fun pixels(): Bitmap = scene.render(++frame * FRAME_NANOS).use { Bitmap.makeFromImage(it) }

    fun placed(): Map<String, PlacedControl> {
        val seen = mutableMapOf<String, Int>()
        return nodes().filter { it.isShown() && (it.isControl() || it.isText()) }.associate { node ->
            val what = "${if (node.config.contains(SemanticsActions.OnClick)) "control" else "text"} '${node.label()}'"
            val index = seen.merge(what, 1, Int::plus)
            "$what #$index" to PlacedControl(what, node.box())
        }
    }

    override fun close() = scene.close()

    companion object {
        private const val SETTLE_FRAMES = 60L
        private const val SETTLE_PASSES = 20

        fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

        fun SemanticsNode.box() = Rect(positionInRoot, size.toSize())

        fun SemanticsNode.isControl() = config.contains(SemanticsActions.OnClick) || config.contains(SemanticsProperties.EditableText)

        fun SemanticsNode.isText() = config.contains(SemanticsProperties.Text)

        fun SemanticsNode.isShown() = layoutInfo.isPlaced && boundsInRoot.width > 0f && boundsInRoot.height > 0f

        fun SemanticsNode.label(): String = flatten(this).firstNotNullOfOrNull { node ->
            (node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
                ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text })?.takeIf { it.isNotBlank() }
        } ?: config.getOrNull(SemanticsProperties.Role)?.toString() ?: "unlabelled"

        fun SemanticsNode.laidOut(): TextLayoutResult? {
            val layouts = mutableListOf<TextLayoutResult>()
            config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            return layouts.singleOrNull()?.takeIf { it.lineCount > 0 && it.layoutInput.text.isNotBlank() }
        }

        fun SemanticsNode.smallestText(): Float? = laidOut()?.layoutInput?.let { input ->
            (input.text.spanStyles.map { it.item.fontSize } + input.style.fontSize).filter { it.isSp }.minOfOrNull { with(input.density) { it.toPx() } }
        }

        fun SemanticsNode.missingHeight(): Float = laidOut()?.let { it.multiParagraph.height - it.size.height } ?: 0f

        // The labels in a scrolling line report boxes that neither move with it nor end where it clips them.
        fun SemanticsNode.scrollingLine(): SemanticsNode? =
            generateSequence(parent) { it.parent }.firstOrNull { it.config.getOrNull(TruncationReasonKey) == READS_IN_FULL }

        // Where the visible glyph lines are, not the text's own box: that one can be as wide as its row.
        fun SemanticsNode.lines(): Rect? {
            val laid = laidOut() ?: return null
            val rows = 0 until laid.lineCount
            return Rect(rows.minOf(laid::getLineLeft), laid.getLineTop(0), rows.maxOf(laid::getLineRight), laid.getLineBottom(rows.last))
                .translate(positionInRoot)
                .intersect(boundsInRoot)
                .takeIf { it.width > 0f && it.height > 0f }
        }
    }
}
