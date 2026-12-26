package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.features.player.PlaybackEndDetailsLabel
import org.viptv.app.features.player.PlaybackEndMoreLikeThisLabel
import org.viptv.app.features.player.PlaybackEndPanel
import org.viptv.app.features.player.PlaybackEndReplayLabel
import org.viptv.app.features.player.PlayerFailureAction
import org.viptv.app.features.player.PlayerFailurePage
import org.viptv.app.features.player.chooseSourceAction
import org.viptv.app.features.player.tvEndStyle
import org.viptv.app.features.player.tvFailureStyle
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class PlayerActionShadowTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val title = Card(MediaIdentity("private-movie", "movie", emptyList()), provider_id = "addon:7", title = "A Movie", badges = emptyList())
    private val captureDir = System.getenv("VIPTV_TV_ACTION_CAPTURE_DIR")?.let(::File)

    private enum class Row(val id: String, val labels: List<String>) {
        Failure("failure", listOf("Try again", "Choose another source", "Back")),
        End("end", listOf(PlaybackEndReplayLabel, PlaybackEndDetailsLabel, PlaybackEndMoreLikeThisLabel)),
    }

    @Test fun everyTvActionHasOneEvenColourFromEdgeToEdge() {
        for ((fontScale, scaleName) in listOf(1f to "default", 1.3f to "larger")) for (row in Row.entries) {
            for (second in listOf(false, true)) {
                val harness = scene(row, fontScale)
                harness.scene.use { scene ->
                    frames(scene, 40)
                    if (second) {
                        val manager = assertNotNull(harness.manager(), "${row.id}: no focus manager")
                        manager.moveFocus(FocusDirection.Right)
                        frames(scene, 40)
                    }
                    val focused = scene.focusedLabel()
                    assertEquals(if (second) row.labels[1] else row.labels[0], focused, "${row.id} $scaleName focus")
                    capture(scene, row.id, scaleName, second)
                    for (label in row.labels) {
                        val bounds = scene.action(label).boundsInRoot
                        val image = scene.render(scene.nextTime()).use { Bitmap.makeFromImage(it) }
                        try {
                            val middle = image.getColor((bounds.left + bounds.width / 2f).toInt(), (bounds.bottom - 8f).toInt())
                            val edge = image.getColor((bounds.right - 10f).toInt(), (bounds.bottom - 8f).toInt())
                            assertTrue(same(middle, edge), "${row.id} ${scaleName} '${label}': right edge ${hex(edge)} differs from middle ${hex(middle)}")
                        } finally { image.close() }
                    }
                }
            }
        }
    }

    @Test fun capturesEveryTvActionShadow() {
        if (captureDir == null) return
        for ((fontScale, scaleName) in listOf(1f to "default", 1.3f to "larger")) for (row in Row.entries) {
            for (second in listOf(false, true)) {
                val harness = scene(row, fontScale)
                harness.scene.use { scene ->
                    frames(scene, 40)
                    if (second) {
                        assertNotNull(harness.manager(), "${row.id}: no focus manager").moveFocus(FocusDirection.Right)
                        frames(scene, 40)
                    }
                    assertEquals(if (second) row.labels[1] else row.labels[0], scene.focusedLabel(), "${row.id} $scaleName focus")
                    capture(scene, row.id, scaleName, second)
                }
            }
        }
    }

    @Test fun removingAnActionTakesItsShadowWithIt() {
        val showBack = mutableStateOf(true)
        val scene = uiScene(1920, 1080) {
            ViptvTheme(television = true) {
                Box(Modifier.fillMaxSize().background(Color(0xFF808080))) {
                    PlayerFailurePage(tvFailureStyle(1f), "Can’t play this title",
                        primary = PlayerFailureAction("Try again", null, {}), choose = chooseSourceAction {},
                        back = if (showBack.value) ({}) else null)
                }
            }
        }
        scene.use { scene ->
            frames(scene, 40)
            val removed = scene.action("Back").boundsInRoot
            showBack.value = false
            frames(scene, 40)
            val image = scene.render(scene.nextTime()).use { Bitmap.makeFromImage(it) }
            try {
                val y = (removed.bottom - 8f).toInt()
                val gone = image.getColor((removed.right - 60f).toInt(), y)
                val backdrop = image.getColor(40, y)
                assertTrue(same(gone, backdrop), "a removed action left its shadow: ${hex(gone)} vs backdrop ${hex(backdrop)}")
            } finally { image.close() }
        }
    }

    private fun same(first: Int, second: Int) = (0..2).all { abs(((first shr (it * 8)) and 0xFF) - ((second shr (it * 8)) and 0xFF)) <= 2 }
    private fun hex(color: Int) = "#" + color.toUInt().toString(16).padStart(8, '0')

    private class Harness(val scene: ImageComposeScene, val manager: () -> FocusManager?)

    @Test fun wrappedTvActionRowsKeepEveryButtonEven() {
        for (row in Row.entries) {
            val harness = scene(row, 1.3f, if (row == Row.Failure) 900 else 720)
            harness.scene.use { scene ->
                frames(scene, 40)
                val bounds = row.labels.map { label -> scene.action(label).boundsInRoot }
                assertTrue(bounds.map { it.top }.distinct().size > 1, "${row.id}: row did not wrap: $bounds")
                val image = scene.render(scene.nextTime()).use { Bitmap.makeFromImage(it) }
                try {
                    for ((label, rect) in row.labels.zip(bounds)) {
                        val middle = image.getColor((rect.left + rect.width / 2f).toInt(), (rect.bottom - 8f).toInt())
                        val edge = image.getColor((rect.right - 10f).toInt(), (rect.bottom - 8f).toInt())
                        assertTrue(same(middle, edge), "${row.id} wrapped '${label}': right edge ${hex(edge)} differs from middle ${hex(middle)}")
                    }
                } finally { image.close() }
            }
        }
    }

    private fun scene(row: Row, fontScale: Float, width: Int = 1920): Harness {
        var manager: FocusManager? = null
        val scene = uiScene(width, 1080, Density(1f, fontScale)) {
            manager = LocalFocusManager.current
            ViptvTheme(television = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    when (row) {
                        Row.Failure -> PlayerFailurePage(tvFailureStyle(1f), "Can’t play this title",
                            primary = PlayerFailureAction("Try again", null, {}), choose = chooseSourceAction {}, back = {})
                        Row.End -> PlaybackEndPanel(tvEndStyle(1f), title, replay = {}, backToDetails = {}, moreLikeThis = {})
                    }
                }
            }
        }
        return Harness(scene) { manager }
    }

    private fun ImageComposeScene.focusedLabel(): String? = nodes(this).firstOrNull {
        it.config.getOrNull(SemanticsProperties.Focused) == true
    }?.let(::text)?.takeIf { it.isNotBlank() }

    private fun ImageComposeScene.action(label: String): SemanticsNode = nodes(this).first {
        text(it) == label && it.config.contains(SemanticsActions.OnClick)
    }

    private var time = 0L
    private fun ImageComposeScene.nextTime(): Long = (time++ * 16_666_667L)

    private fun frames(scene: ImageComposeScene, count: Int) = repeat(count) { scene.renderFrame(scene.nextTime()) }

    private fun capture(scene: ImageComposeScene, row: String, scale: String, second: Boolean) {
        val dir = captureDir ?: return
        dir.mkdirs()
        val file = File(dir, "$row-${if (second) "second" else "primary"}-$scale.png")
        scene.render(scene.nextTime()).use { image -> image.encodeToData()!!.use { file.writeBytes(it.bytes) } }
        pumpSceneEvents()
    }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private inline fun <T> ImageComposeScene.use(block: (ImageComposeScene) -> T): T = try { block(this) } finally { close() }
}
