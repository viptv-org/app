@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import java.io.File
import kotlin.math.roundToInt
import org.viptv.app.theme.LocalTvTextScale
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

internal enum class FormFactor { Touch, Pointer, Television }

internal class TestSurface(
    val name: String,
    val widthDp: Int,
    val heightDp: Int,
    val density: Float,
    val formFactor: FormFactor,
    val fontScale: Float = 1f,
    val tvTextScale: Float = 1f,
    val browser: Boolean = false,
) {
    val width: Int get() = px(widthDp)
    val height: Int get() = px(heightDp)
    val television: Boolean get() = formFactor == FormFactor.Television
    val pointer: Boolean get() = formFactor == FormFactor.Pointer
    val desktop: Boolean get() = pointer && !browser
    val compact: Boolean get() = widthDp < 640

    fun px(dp: Int): Int = (dp * density).roundToInt()
    fun px(dp: Float): Float = dp * density

    @Suppress("UNUSED_PARAMETER")
    fun scene(images: DeterministicImageLoaderRule, heightDp: Int = this.heightDp, content: @Composable () -> Unit): ImageComposeScene {
        requireUiThread()
        return ImageComposeScene(width, px(heightDp), Density(density, fontScale)) {
            CompositionLocalProvider(LocalTvTextScale provides tvTextScale, content = content)
        }
    }

    @Composable fun Themed(content: @Composable () -> Unit) {
        ViptvTheme(television, pointer = pointer) { Surface(Modifier.fillMaxSize(), color = Palette.background) { content() } }
    }

    override fun toString() = name
}

internal object Surfaces {
    val phone = TestSurface("phone", 390, 844, 3f, FormFactor.Touch)
    val phoneFractional = TestSurface("phone-2.6x", 390, 844, 2.6f, FormFactor.Touch)
    val phoneLargeFont = TestSurface("phone-large-font", 390, 844, 3f, FormFactor.Touch, fontScale = 1.3f)
    val phoneLargeFont2 = TestSurface("phone-large-font-2", 390, 844, 3f, FormFactor.Touch, fontScale = 2f)
    val phoneLandscapeSmallLargeFont = TestSurface("phone-landscape-small-large-font", 568, 320, 2f, FormFactor.Touch, fontScale = 2f)
    val tablet = TestSurface("tablet", 1280, 800, 2f, FormFactor.Touch)
    val tv = TestSurface("tv", 960, 540, 2f, FormFactor.Television)
    val tvLargeText = TestSurface("tv-large-text", 960, 540, 2f, FormFactor.Television, tvTextScale = 1.3f)
    val tvLargeText2 = TestSurface("tv-large-text-2", 960, 540, 2f, FormFactor.Television, tvTextScale = 2f)
    val desktop1280 = TestSurface("desktop-1280", 1280, 800, 1f, FormFactor.Pointer)
    val desktop1440 = TestSurface("desktop-1440", 1440, 900, 1f, FormFactor.Pointer)
    val web = TestSurface("web-1280", 1280, 800, 1f, FormFactor.Pointer, browser = true)
    val webHiDpi = TestSurface("web-1280-2x", 1280, 800, 2f, FormFactor.Pointer, browser = true)
    val webPhone = TestSurface("web-phone", 390, 844, 1f, FormFactor.Pointer, browser = true)
    val webPhoneHiDpi = TestSurface("web-phone-2x", 390, 844, 2f, FormFactor.Pointer, browser = true)

    val all = listOf(phone, phoneFractional, phoneLargeFont, phoneLargeFont2, phoneLandscapeSmallLargeFont, tablet,
        tv, tvLargeText, tvLargeText2, desktop1280, desktop1440, web, webHiDpi, webPhone, webPhoneHiDpi)

    fun selected(): List<TestSurface> {
        val only = System.getenv("VIPTV_SURFACES")?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        return if (only.isNullOrEmpty()) all else all.filter { it.name in only }
    }
}

internal fun ImageComposeScene.capture(directoryVariable: String, surface: TestSurface, name: String, nanos: Long) {
    val dir = System.getenv(directoryVariable) ?: return
    val target = File(dir, surface.name).apply { mkdirs() }
    render(nanos).use { image -> image.encodeToData()!!.use { File(target, "$name.png").writeBytes(it.bytes) } }
}
