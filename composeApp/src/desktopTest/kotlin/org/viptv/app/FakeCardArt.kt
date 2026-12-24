package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.network.HttpException
import coil3.network.NetworkResponse
import coil3.request.SuccessResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import java.util.concurrent.atomic.AtomicInteger

internal const val BackgroundInk = 0xFF10D040.toInt()
internal const val PosterInk = 0xFFE01020.toInt()
internal const val LogoInk = 0xFFFF00FF.toInt()

internal class FakeCardArt(private val draw: (String) -> Bitmap = { plainArt(it) }) {
    private val run = "show-${runs.incrementAndGet()}"
    private val gone = mutableSetOf<String>()
    private val held = mutableMapOf<String, CompletableDeferred<Unit>>()
    private val asked = RecordedList<String>()

    val show = MediaIdentity(run, "series", emptyList())
    val still = url("still")
    val background = url("background")
    val poster = url("poster")
    val logo = url("logo")

    fun url(name: String) = "https://art.example/$run/$name"
    fun missing(vararg urls: String) { gone += urls }
    fun hold(url: String) { held[url] = CompletableDeferred() }
    fun release(url: String) { held.getValue(url).complete(Unit) }
    fun requests(url: String) = asked.count { it == url }

    fun episode(title: String = "Harbour Lights", still: String? = this.still, poster: String? = this.poster, logo: String? = null, year: Long? = null) =
        Card(MediaIdentity("$run:1:4", "series", emptyList(), EpisodeCoordinates("aired", 1, 4)), provider_id = "fixture", title = title,
            badges = emptyList(), landscape = still, poster = poster, logo = logo, parent_identity = show, metadata = year?.let { CardMetadata(year = it) })

    fun <T> served(block: () -> T): T {
        val context = PlatformContext.INSTANCE
        val previous = SingletonImageLoader.get(context)
        val loader = ImageLoader.Builder(context).coroutineContext(Dispatchers.Unconfined)
            .fetcherCoroutineContext(Dispatchers.Unconfined).decoderCoroutineContext(Dispatchers.Unconfined)
            .components {
                add(Interceptor { chain ->
                    val url = chain.request.data.toString()
                    asked += url
                    held[url]?.await()
                    if (url in gone) throw HttpException(NetworkResponse(code = 404))
                    SuccessResult(draw(url).asImage(), chain.request, DataSource.MEMORY)
                })
            }.build()
        SingletonImageLoader.setUnsafe(loader)
        try { return block() } finally { SingletonImageLoader.setUnsafe(previous); loader.shutdown() }
    }

    companion object {
        private val runs = AtomicInteger()

        fun plainArt(url: String): Bitmap = when (url.substringAfterLast('/')) {
            "logo" -> logoArt { canvas -> canvas.drawRect(Rect.makeLTRB(20f, 20f, 580f, 180f), Paint().apply { color = LogoInk }) }
            "poster" -> Bitmap().apply { allocN32Pixels(200, 300); erase(PosterInk) }
            else -> Bitmap().apply { allocN32Pixels(320, 180); erase(BackgroundInk) }
        }

        fun logoArt(draw: (Canvas) -> Unit): Bitmap = Bitmap().apply {
            allocN32Pixels(600, 200)
            erase(0)
            draw(Canvas(this))
        }
    }
}

internal class Look(val width: Int, val height: Int, val pixels: IntArray, nodes: List<SemanticsNode>) {
    val texts = nodes.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
    val tags = nodes.mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
    val background = pixels.count { leads(it, 8) }
    val poster = pixels.count { leads(it, 16) }

    fun count(color: Int) = pixels.count { it == color }

    fun crop(left: Int, top: Int, width: Int, height: Int) =
        Look(width, height, IntArray(width * height) { pixels[(top + it / width) * this.width + left + it % width] }, emptyList())

    // Scrims and blurs darken a picture but keep its hue.
    private fun leads(color: Int, shift: Int): Boolean {
        val lead = color shr shift and 0xFF
        return lead >= 24 && listOf(0, 8, 16).all { it == shift || lead >= 2 * (color shr it and 0xFF) }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
internal fun ImageComposeScene.look(timeNanos: Long): Look {
    val pixels = render(timeNanos).use { it.toComposeImageBitmap().toPixelMap() }
    val look = Look(pixels.width, pixels.height, pixels.buffer, semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) })
    pumpSceneEvents()
    return look
}

private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
