package org.viptv.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Rule
import org.viptv.app.cast.CastEvent
import org.viptv.app.components.ScrollEdgeFadeHeight
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestTimeout(180)
class BottomBarFadeTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val phones = listOf("phone-390", "phone-360", "phone-landscape-small").map(NoticeLayout::named)
    private val textSizes = listOf(1f, 1.3f, 1.5f, 2f)
    private val fade = ScrollEdgeFadeHeight.value.toInt()

    private fun NoticeStage.open(textSize: Float, offline: Boolean, casting: Boolean) {
        castMessageGone(); banner(false)
        open(Screen.Home, textSize)
        banner(offline)
        if (casting) { cast(true); castHears(CastEvent.FirstFrame(null)) }
        frames(40)
    }

    private fun NoticeStage.assertThePlayerIsSolid(end: Int, what: String) {
        val player = assertNotNull(castMiniBounds())
        val top = player.top.toInt()
        pixels().use { shown ->
            for (x in listOf(player.left.toInt() + 5, player.right.toInt() - 5)) {
                val darkened = (top + 3 until end).filter { shown.getColor(x, it) != Palette.raised.toArgb() }
                assertTrue(end - top > 60 && darkened.isEmpty(), "$name, $what: at x $x the player from $top to $end is another colour at $darkened")
            }
        }
    }

    @Test fun theCastPlayerIsSolidDownToTheTabBar() {
        for (phone in phones) NoticeStage(phone, deterministicImages).use { stage ->
            for (size in textSizes) for (offline in listOf(false, true)) {
                stage.open(size, offline, casting = true)
                stage.assertThePlayerIsSolid(phone.tabBar(Screen.Home)?.top?.toInt() ?: phone.height, "offline banner $offline")
            }
        }
    }

    @Test fun theCastPlayerIsSolidWhileTheTabBarIsHidden() {
        for (phone in phones) NoticeStage(phone, deterministicImages).use { stage ->
            stage.open(1f, offline = false, casting = true)
            val before = assertNotNull(stage.castMiniBounds()).top
            repeat(3) { stage.scroll(100f); stage.frames(2) }
            stage.frames(40)
            assertTrue(phone.tabBar(Screen.Home) == null || assertNotNull(stage.castMiniBounds()).top > before, "${stage.name}: the player stayed at $before")
            stage.assertThePlayerIsSolid(phone.height, "scrolled down")
        }
    }

    @Test fun thePageStillFadesIntoTheTabBar() {
        for (phone in phones) NoticeStage(phone, deterministicImages).use { stage ->
            val tabs = phone.tabBar(Screen.Home)?.top?.toInt() ?: return@use
            stage.open(1f, offline = false, casting = true)
            stage.open(1f, offline = false, casting = false)
            stage.pixels().use { shown ->
                fun strongest(y: Int) = (0 until phone.width).maxOf { shown.getColor(it, y).awayFrom(Palette.background) }
                assertTrue(strongest(tabs - fade - 1) > 40, "${stage.name}: the page shows nothing above the fade")
                assertTrue(strongest(tabs - 1) <= 12, "${stage.name}: the page is ${strongest(tabs - 1)} away from the ground at the tab bar")
            }
        }
    }

    @Test fun theOfflineBannerStaysOutOfTheFade() {
        for (phone in phones) NoticeStage(phone, deterministicImages).use { stage ->
            for (size in textSizes) {
                stage.open(size, offline = true, casting = false)
                val fadeStarts = (phone.tabBar(Screen.Home)?.top ?: continue) - fade
                val banner = assertNotNull(stage.bannerBounds())
                assertTrue(banner.bottom <= fadeStarts, "${stage.name}: the banner ends at ${banner.bottom}, the fade starts at $fadeStarts")
            }
        }
    }

    private fun Int.awayFrom(ground: Color): Int = listOf(16, 8, 0).maxOf { abs((this shr it and 0xFF) - (ground.toArgb() shr it and 0xFF)) }
}
