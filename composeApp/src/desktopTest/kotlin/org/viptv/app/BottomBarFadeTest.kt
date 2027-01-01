package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.cast.CastEvent
import org.viptv.app.components.BottomBarHeight
import org.viptv.app.components.PhoneBottomBar
import org.viptv.app.components.ScrollEdgeFadeHeight
import org.viptv.app.components.bottomBarSlide
import org.viptv.app.connection.ClientPlatform
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestTimeout(180)
@RunWith(CaseRunner::class)
internal class BottomBarFadeTest {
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

    @Test @Each("phones") fun theCastPlayerIsSolidDownToTheTabBar(phone: NoticeLayout) = NoticeStage(phone, deterministicImages).use { stage ->
        for (size in textSizes) for (offline in listOf(false, true)) {
            stage.open(size, offline, casting = true)
            stage.assertThePlayerIsSolid(phone.tabBar(Screen.Home)?.top?.toInt() ?: phone.height, "offline banner $offline")
        }
    }

    @Test @Each("phones") fun theCastPlayerIsSolidWhileTheTabBarIsHidden(phone: NoticeLayout) = NoticeStage(phone, deterministicImages).use { stage ->
        stage.open(1f, offline = false, casting = true)
        val before = assertNotNull(stage.castMiniBounds()).top
        repeat(3) { stage.scroll(100f); stage.frames(2) }
        stage.frames(40)
        assertTrue(phone.tabBar(Screen.Home) == null || assertNotNull(stage.castMiniBounds()).top > before, "${stage.name}: the player stayed at $before")
        stage.assertThePlayerIsSolid(phone.height, "scrolled down")
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test @Each("phones") fun onlyAndroidLeavesThePageClearUpToTheTabs(phone: NoticeLayout) {
        val tabs = phone.height - BottomBarHeight.value.toInt()
        for (platform in listOf(ClientPlatform.AndroidPhone, ClientPlatform.Ios)) {
            val scene = uiScene(phone.width, phone.height) {
                ViptvTheme(false) {
                    Box(Modifier.fillMaxSize().background(Color.White), contentAlignment = Alignment.BottomCenter) {
                        PhoneBottomBar(Screen.Home, {}, bottomBarSlide(false), bottomBarFade(platform, castMiniOverlay = false))
                    }
                }
            }
            try {
                scene.render(0L).use { image ->
                    Bitmap.makeFromImage(image).use { shown ->
                        assertEquals(Palette.background.toArgb(), shown.getColor(1, tabs), "$platform solid bar")
                        if (platform == ClientPlatform.AndroidPhone) {
                            for (y in tabs - fade until tabs) assertEquals(Color.White.toArgb(), shown.getColor(1, y), "row $y")
                        } else {
                            assertEquals(Color.White.toArgb(), shown.getColor(1, tabs - fade - 1))
                            assertTrue(Color(shown.getColor(1, tabs - 1)).red < 0.5f, "$platform fade")
                        }
                    }
                }
            } finally { scene.close() }
        }
    }

    @Test @Each("phones") fun theOfflineBannerStaysOutOfTheFade(phone: NoticeLayout) = NoticeStage(phone, deterministicImages).use { stage ->
        for (size in textSizes) {
            stage.open(size, offline = true, casting = false)
            val fadeStarts = (phone.tabBar(Screen.Home)?.top ?: continue) - fade
            val banner = assertNotNull(stage.bannerBounds())
            assertTrue(banner.bottom <= fadeStarts, "${stage.name}: the banner ends at ${banner.bottom}, the fade starts at $fadeStarts")
        }
    }
}
