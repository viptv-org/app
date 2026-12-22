package org.viptv.app.images

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.toArgb
import coil3.size.Size
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.viptv.app.theme.Palette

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

    @Test fun aHardwareBitmapIsReadThroughACopy() {
        val hardware = checkNotNull(bars(Color.BLACK).copy(Bitmap.Config.HARDWARE, false))
        assertEquals(Bitmap.Config.HARDWARE, hardware.config)
        assertEquals(Palette.text.toArgb(), art(hardware).getPixel(5, 40))
    }

    @Test fun aHardwareBitmapWithoutMarginsTurnsLightToo() {
        val full = bars(Color.BLACK).apply { for (y in 0 until 80) setPixel(319, y, Color.BLACK) }
        val light = art(checkNotNull(full.copy(Bitmap.Config.HARDWARE, false)))
        assertEquals(320 to 80, light.width to light.height)
        assertEquals(Palette.text.toArgb(), light.getPixel(319, 40))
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
