package org.viptv.app.images

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.toArgb
import coil3.size.Size
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLegacyBitmap
import org.viptv.app.theme.Palette

@Implements(Bitmap::class)
class LockedHardwareBitmap : ShadowLegacyBitmap() {
    private fun requirePixelAccess() = check(getConfig() != Bitmap.Config.HARDWARE) { "pixel access is not supported on hardware bitmaps" }

    @Implementation public override fun getPixel(x: Int, y: Int): Int {
        requirePixelAccess()
        return super.getPixel(x, y)
    }

    @Implementation public override fun getPixels(pixels: IntArray, offset: Int, stride: Int, x: Int, y: Int, width: Int, height: Int) {
        requirePixelAccess()
        super.getPixels(pixels, offset, stride, x, y, width, height)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TitleLogoArtTest {
    private fun bars(vararg colours: Int): Bitmap = Bitmap.createBitmap(320, 80, Bitmap.Config.ARGB_8888).also { logo ->
        for (x in 0 until 320) if (x % 40 < 20) for (y in 0 until 80) logo.setPixel(x, y, colours[x / 40 % colours.size])
    }

    private fun art(input: Bitmap) = runBlocking { TitleLogoArt.transform(input, Size.ORIGINAL) }

    @Test fun aBlackLogoTurnsLightAndKeepsItsShape() {
        val light = art(bars(Color.BLACK))
        assertEquals(300, light.width)
        for (x in 0 until light.width) assertEquals("x=$x", if (x % 40 < 20) Palette.text.toArgb() else 0, light.getPixel(x, 40))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.LEGACY) @Config(shadows = [LockedHardwareBitmap::class])
    fun aHardwareBitmapIsReadThroughACopy() {
        fun hardware(logo: Bitmap) = checkNotNull(logo.copy(Bitmap.Config.HARDWARE, false)).also {
            assertThrows(IllegalStateException::class.java) { it.getPixel(5, 40) }
        }
        val cropped = art(hardware(bars(Color.WHITE)))
        assertEquals(300 to 80, cropped.width to cropped.height)
        assertEquals(listOf(Color.WHITE, 0), listOf(5, 25).map { cropped.getPixel(it, 40) })
        val withoutMargins = art(hardware(bars(Color.WHITE).apply { for (y in 0 until 80) setPixel(319, y, Color.WHITE) }))
        assertEquals(320 to 80, withoutMargins.width to withoutMargins.height)
        assertEquals("a software canvas can draw it", Bitmap.Config.ARGB_8888, withoutMargins.config)
    }

    @Test fun aReadableLogoKeepsEveryPixel() {
        val full = Bitmap.createBitmap(320, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE); setPixel(9, 9, Color.RED) }
        assertTrue(full.sameAs(art(full)))
    }

    @Test fun aLogoWithALostNameLeavesThePlaceToTheText() {
        val blank = art(bars(Color.rgb(10, 16, 60), Color.rgb(10, 16, 60), Color.rgb(10, 16, 60), Color.RED))
        assertEquals(1 to 1, blank.width to blank.height)
        assertEquals(0, blank.getPixel(0, 0))
    }
}
