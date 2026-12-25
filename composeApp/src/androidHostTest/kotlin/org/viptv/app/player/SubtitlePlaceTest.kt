package org.viptv.app.player

import androidx.media3.common.util.UnstableApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@UnstableApi
class SubtitlePlaceTest {
    /** The text's bottom edge in the player, from its top. */
    private fun SubtitlePlace.textEnd(y: Int) = y + height - bottom - textBottom * (height - top - bottom)

    @Test fun textRestsWhereMedia3PutsItAndRisesByTheLift() {
        val rest = subtitlePlace(1920, 1080, 0, 0, 1920, 1080, null, 0f)
        assertEquals(listOf(0, 0, 0, 0), listOf(rest.left, rest.top, rest.right, rest.bottom))
        assertEquals(.08f, rest.textBottom, .001f)
        assertEquals(1f, rest.textStretch)
        assertEquals(.28f, subtitlePlace(1920, 1080, 0, 0, 1920, 1080, null, .2f).textBottom, .001f)
    }

    @Test fun theLiftIsAShareOfThePlayerWhateverThePictureShape() {
        val shapes = mapOf("16:9" to listOf(1920, 1080, 0, 0, 1920, 1080), "letterboxed on a tall phone" to listOf(1080, 2400, 0, 896, 1080, 608),
            "pillarboxed 4:3" to listOf(2400, 1080, 480, 0, 1440, 1080), "filling a wide phone" to listOf(2400, 1080, 0, -135, 2400, 1350),
            "filling a square" to listOf(1000, 1000, -389, 0, 1778, 1000))
        shapes.forEach { (name, shape) ->
            val (playerWidth, playerHeight, x, y) = shape
            val (width, height) = shape.drop(4)
            fun place(lift: Float, controls: Int? = null) = subtitlePlace(playerWidth, playerHeight, x, y, width, height, controls, lift)
            val rest = place(0f)
            assertTrue(rest.textEnd(y) <= playerHeight && x + rest.left >= 0 && x + width - rest.right <= playerWidth && y + rest.top >= 0, "$name stays on the screen")
            val rise = rest.textEnd(y) - place(.1f).textEnd(y)
            assertEquals(minOf(playerHeight * .1f, rest.textEnd(y) - playerHeight * .5f), rise, 1f, name)
            val controls = (playerHeight * .7f).toInt()
            listOf(0f, .1f, .2f).forEach { lift ->
                assertTrue(place(lift, controls).textEnd(y) <= controls, "$name at $lift clears the controls")
            }
            assertTrue(place(.4f, playerHeight / 5).textEnd(y) >= playerHeight * .5f - 1, "$name never passes the middle")
        }
    }

    @Test fun textKeepsItsSizeInAPaddedLayer() {
        val place = subtitlePlace(1920, 1080, 0, 0, 1920, 1080, 810, 0f)
        assertEquals(270, place.bottom)
        assertEquals(1080f / 810, place.textStretch, .001f)
    }
}
