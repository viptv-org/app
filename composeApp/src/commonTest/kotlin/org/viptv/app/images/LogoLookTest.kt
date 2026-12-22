package org.viptv.app.images

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import kotlin.test.Test
import kotlin.test.assertEquals

class LogoLookTest {
    private class Logo {
        val pixels = IntArray(WIDTH * HEIGHT)

        fun box(left: Int, top: Int, right: Int, bottom: Int, colour: Int) = apply {
            for (y in top.coerceAtLeast(0) until bottom.coerceAtMost(HEIGHT))
                for (x in left.coerceAtLeast(0) until right.coerceAtMost(WIDTH)) pixels[y * WIDTH + x] = colour
        }

        fun letters(colour: Int, which: IntRange = 0..5, grow: Int = 0, height: Int = 120, top: Int = 20) = apply {
            for (letter in which) {
                val left = 20 + letter * 100
                box(left - grow, top - grow, left + 20 + grow, top + height + grow, colour)
                box(left + 50 - grow, top - grow, left + 70 + grow, top + height + grow, colour)
                box(left - grow, top + height / 2 - 10 - grow, left + 70 + grow, top + height / 2 + 10 + grow, colour)
            }
        }

        fun look() = logoLook(WIDTH, HEIGHT, pixels)
    }

    @Test fun lettersThatStandOutStayAsDrawn() {
        assertEquals(LogoLook.AsDrawn, Logo().letters(WHITE).look(), "white")
        assertEquals(LogoLook.AsDrawn, Logo().letters(BLACK, grow = 6).letters(WHITE).look(), "white with a dark outline")
        assertEquals(LogoLook.AsDrawn, Logo().letters(WHITE, grow = 4).letters(BLACK).look(), "black with a light outline")
        assertEquals(LogoLook.AsDrawn, Logo().box(0, 0, WIDTH, HEIGHT, WHITE).letters(BLACK).look(), "black on its own light box")
        assertEquals(LogoLook.AsDrawn, Logo().letters(DARK_RED).look(), "deep red")
        assertEquals(LogoLook.AsDrawn, Logo().letters(BLACK, 0..0).letters(WHITE, 1..5).look(), "white name beside a dark emblem")
        assertEquals(LogoLook.AsDrawn, Logo().box(0, 0, WIDTH, HEIGHT, FAINT_SHADOW).letters(WHITE, 1..3).look(), "white in a wide soft shadow")
    }

    @Test fun darkLettersOfOneColourTurnLight() {
        assertEquals(LogoLook.Light, Logo().letters(BLACK).look(), "black")
        assertEquals(LogoLook.Light, Logo().letters(DARK_GREY).look(), "dark grey")
        assertEquals(LogoLook.Light, Logo().letters(NAVY).look(), "dark blue")
    }

    @Test fun aNameLostInTheDarkFallsBackToTheTextTitle() {
        assertEquals(LogoLook.TextTitle, Logo().letters(NAVY, 0..4).letters(RED, 5..5).look(), "dark blue with one red letter")
        assertEquals(LogoLook.TextTitle, Logo().letters(WHITE, 0..2).letters(BLACK, 3..5).look(), "half the name in black")
        assertEquals(LogoLook.TextTitle, Logo().letters(BLACK, height = 110, top = 0).letters(RED, height = 20, top = 150).look(), "black over a red tagline")
        assertEquals(LogoLook.TextTitle, Logo().box(0, 0, WIDTH, HEIGHT, DARK_GREY).look(), "a solid dark box")
        assertEquals(LogoLook.TextTitle, Logo().box(0, 0, WIDTH, HEIGHT, DARK_GREY).letters(BLACK).look(), "black on its own dark box")
        assertEquals(LogoLook.TextTitle, Logo().look(), "nothing drawn")
    }

    @Test fun aLogoWhosePixelsCannotBeReadFallsBackToTheTextTitle() {
        val sealed = object : ImageBitmap {
            override val width = WIDTH
            override val height = HEIGHT
            override val colorSpace: ColorSpace = ColorSpaces.Srgb
            override val hasAlpha = true
            override val config = ImageBitmapConfig.Gpu
            override fun prepareToDraw() = Unit
            override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) =
                throw IllegalStateException("no pixel access")
        }
        val art = titleLogoArt(sealed)
        assertEquals(1 to 1, art.width to art.height)
    }

    private companion object {
        const val WIDTH = 640
        const val HEIGHT = 180
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
        const val DARK_GREY = 0xFF202022.toInt()
        const val NAVY = 0xFF0A103C.toInt()
        const val RED = 0xFFE61E1E.toInt()
        const val DARK_RED = 0xFF9F0000.toInt()
        const val FAINT_SHADOW = 0x50000000
    }
}
