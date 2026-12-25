package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Rule
import org.viptv.app.components.ShowBackgrounds
import org.viptv.app.connection.hydrateV4CardJson
import org.viptv.app.features.home.MediaCard
import org.viptv.app.features.home.TvCatalogCard
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import java.io.File
import kotlin.test.Test

@OptIn(ExperimentalComposeUiApi::class)
@TestTimeout(180)
class CardPictureCaptureTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Layout(val name: String, val television: Boolean, val density: Float, val width: Int, val draw: @Composable (Card, Modifier) -> Unit)

    private fun touch(name: String, density: Float, width: Int, labelScale: Float = 1f) = Layout(name, false, density, width) { card, modifier ->
        MediaCard(card, width, open = {}, labelScale = labelScale, modifier = modifier)
    }

    private val layouts = listOf(
        Layout("tv", true, 2f, 192) { card, modifier -> TvCatalogCard(card, .5f, false, modifier, focused = {}, open = {}) },
        touch("phone", 3f, 240), touch("tablet", 2f, 300), touch("desktop", 2f, 280), touch("web", 2f, 212, 12f / 14f),
    )

    private class State(val label: String, val card: FakeCardArt.() -> Card)

    private val states = listOf(
        State("No picture, with a logo") { episode("Harbour Lights", poster = null, logo = url("logo-Harbour Lights"), year = 2031) },
        State("No picture, no logo") { episode("Quiet Orchard", poster = null, year = 2028) },
        State("No still, the show has a background") {
            hydrateV4CardJson(buildJsonObject {
                putJsonObject("identity") { put("id", "${show.id}:1:4"); put("kind", "series"); putJsonArray("ids") {}; putJsonObject("episode") { put("order", "aired"); put("episode", 4) } }
                putJsonObject("parent_identity") { put("id", show.id); put("kind", "series"); putJsonArray("ids") {} }
                put("background", background)
            }, emptyList(), ShowBackgrounds)
            episode("Northern Ferry", poster = null, logo = url("logo-Northern Ferry"), year = 2030)
        },
    )

    @Test fun captureCardsWithoutTheirOwnPicture() {
        val directory = File(System.getenv("VIPTV_CARD_PICTURE_CAPTURE_DIR") ?: return).apply { mkdirs() }
        for (layout in layouts) {
            val rows = listOf(false, true).map { focused -> states.map { cell(layout, it, focused) } }
            val width = rows.first().sumOf { it.width }
            val height = rows.sumOf { it.first().height }
            Surface.makeRasterN32Premul(width, height).use { sheet ->
                rows.forEachIndexed { row, cells ->
                    cells.forEachIndexed { column, image -> sheet.canvas.drawImage(image, (column * image.width).toFloat(), (row * image.height).toFloat()) }
                }
                sheet.makeImageSnapshot().use { image -> image.encodeToData()!!.use { File(directory, "${layout.name}.png").writeBytes(it.bytes) } }
            }
            rows.flatten().forEach { it.close() }
        }
    }

    private fun cell(layout: Layout, state: State, focused: Boolean): Image {
        val art = FakeCardArt { sceneArt(it) }.apply { missing(still) }
        return art.served {
            val card = state.card(art)
            val width = ((layout.width + 2 * MARGIN) * layout.density).toInt()
            val height = ((layout.width * 9 / 16 + 2 * MARGIN + 84) * layout.density).toInt()
            val scene = uiScene(width, height, Density(layout.density)) {
                ViptvTheme(layout.television) {
                    Column(Modifier.fillMaxSize().background(Palette.background).padding(MARGIN.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(if (focused) "${state.label}, focused" else state.label, color = Palette.tertiary, fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1)
                        val requester = remember { FocusRequester() }
                        layout.draw(card, Modifier.focusRequester(requester))
                        if (focused) LaunchedEffect(Unit) { requester.requestFocus() }
                    }
                }
            }
            try {
                for (frame in 0L until SETTLE) scene.renderFrame(frame * FRAME_NANOS)
                scene.render(SETTLE * FRAME_NANOS)
            } finally {
                scene.close()
            }
        }
    }

    private companion object {
        const val MARGIN = 16
        const val SETTLE = 60L

        fun sceneArt(url: String): Bitmap {
            val name = url.substringAfterLast('/')
            return if (name.startsWith("logo-")) logo(name.removePrefix("logo-")) else coast()
        }

        fun logo(title: String) = FakeCardArt.logoArt { canvas ->
            val font = Font(checkNotNull(FontMgr.default.makeFromFile("src/commonMain/composeResources/font/onest_700.ttf")), 78f)
            title.uppercase().split(' ').forEachIndexed { line, word -> canvas.drawString(word, 20f, 86f + line * 84f, font, Paint().apply { color = 0xFFF6E7C1.toInt() }) }
        }

        fun coast(): Bitmap = Bitmap().apply {
            allocN32Pixels(1280, 720)
            val canvas = Canvas(this)
            for (band in 0 until 180) canvas.drawRect(Rect.makeXYWH(0f, band * 4f, 1280f, 4f), Paint().apply {
                color = Color.makeRGB(29 + band * 195 / 180, 58 + band * 80 / 180, 95 - band * 4 / 180)
            })
            canvas.drawCircle(900f, 330f, 70f, Paint().apply { color = 0xFFFFD9A0.toInt() })
            for ((top, tint) in listOf(400f to 0xFF6B4A5C, 480f to 0xFF3F3550, 570f to 0xFF1E2238)) {
                val hill = PathBuilder().moveTo(0f, 720f).lineTo(0f, top + 60f).cubicTo(320f, top - 90f, 620f, top + 120f, 860f, top)
                    .cubicTo(1010f, top - 60f, 1160f, top + 40f, 1280f, top - 20f).lineTo(1280f, 720f).closePath().detach()
                canvas.drawPath(hill, Paint().apply { color = tint.toInt() })
            }
        }
    }
}
