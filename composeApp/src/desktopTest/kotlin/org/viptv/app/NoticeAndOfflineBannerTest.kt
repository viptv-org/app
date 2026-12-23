package org.viptv.app

import androidx.compose.ui.geometry.Rect
import org.junit.Rule
import org.viptv.app.NoticeLayout.Kind
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestTimeout(180)
class NoticeAndOfflineBannerTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val notices = listOf(AppNotice(ADDED_TO_MY_LIST, serial = 1L), AppNotice(LONG, serial = 2L),
        AppNotice(REMOVED_FROM_MY_LIST, NoticeAction.Undo, 3L), AppNotice(LONG, NoticeAction.Undo, 4L))

    private fun NoticeStage.problems(step: String): List<String> {
        val notice = noticeBounds() ?: return listOf("$name, $step: no notice")
        val banner = bannerBounds() ?: return listOf("$name, $step: no banner")
        val floor = layout.tabBar(screen)?.top ?: (layout.height - layout.bottom).toFloat()
        val line = if (layout.kind == Kind.Television) 32f else 20f
        return listOfNotNull(
            "covers the banner: $notice over $banner".takeIf { notice.overlaps(banner) },
            "leaves the page at $floor: $notice under $banner".takeIf { notice.bottom > floor + .5f || notice.top < -.5f || notice.left < -.5f || notice.right > layout.width + .5f },
            "has no room for a line of text: $notice".takeIf { notice.height < line },
        ).map { "$name, $step: $it" }
    }
    private fun NoticeStage.returned(alone: Rect) = noticeBounds().let { now ->
        listOfNotNull("$name: the banner stays".takeIf { bannerBounds() != null }, "$name: the notice is at $now, not back at $alone".takeIf { now != alone })
    }

    private fun everywhere(check: NoticeStage.() -> List<String>) {
        val problems = NoticeLayout.all.flatMap { layout -> NoticeStage(layout).use { shown ->
            layout.textSizes.flatMap { size -> listOf(Screen.Home, Screen.Details).flatMap { screen -> shown.open(screen, size); shown.check() } }
        } }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "${problems.size} problems:\n"))
    }

    @Test fun aNoticeNeverMeetsTheOfflineBanner() = everywhere {
        banner(true); frames(1)
        notices.flatMapIndexed { index, shown ->
            notice(shown); frames(1)
            problems("notice $index")
        }
    }

    @Test fun aNoticeMovesOutOfTheBannersWayAndBackWithIt() = everywhere {
        notice(notices[1]); frames(1)
        val alone = assertNotNull(noticeBounds())
        banner(true); frames(1)
        val found = problems("the banner arrives")
        banner(false); frames(1)
        found + returned(alone)
    }

    @Test fun theCastToastKeepsClearOfTheBannerToo() {
        val problems = NoticeLayout.all.filter { it.kind == Kind.Touch }.flatMap { layout -> NoticeStage(layout).use { shown ->
            layout.textSizes.mapNotNull { size ->
                shown.open(Screen.Home, size); shown.banner(true); shown.castTakenOver(); shown.frames(2)
                val toast = assertNotNull(shown.castToastBounds(), "${layout.name}: no cast toast")
                val banner = assertNotNull(shown.bannerBounds(), "${layout.name}: no banner")
                "${layout.name} at text $size: $toast over $banner".takeIf { toast.overlaps(banner) }
            }
        } }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "${problems.size} problems:\n"))
    }

    @Test fun aPressThatOpensNothingAnswersInItsFrameWithoutRepeatingTheBanner() {
        for (layout in NoticeLayout.all.filter { it.kind == Kind.Touch }) NoticeStage(layout).use { shown ->
            for (screen in listOf(Screen.Home, Screen.Details)) {
                shown.open(screen, 1f); shown.banner(true); shown.frames(1)
                assertEquals(1, shown.count(OFFLINE_NO_NETWORK), "${layout.name} on $screen: the banner")
                shown.controller.playTitle(PreviewData.home.rows.first().cards.first()); shown.frames(1)
                assertEquals(1, shown.count(OFFLINE_ACTION_REASON), "${layout.name} on $screen: the press is answered in its frame")
                assertEquals(1, shown.count(OFFLINE_NO_NETWORK), "${layout.name} on $screen: only the banner says it")
                assertEquals(screen, shown.controller.state.value.screen)
            }
        }
    }

    @Test fun capturesTheNoticeUnderTheBanner() {
        val dir = System.getenv("VIPTV_NOTICE_CAPTURE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        for ((name, size) in listOf("tv" to 1f, "tv" to 1.3f, "phone-390" to 1f, "phone-landscape-small" to 2f, "tablet-landscape" to 1f, "desktop-1280" to 1f))
            NoticeStage(NoticeLayout.named(name)).use { shown ->
                for (screen in listOf(Screen.Home, Screen.Details)) {
                    shown.open(screen, size); shown.banner(true); shown.notice(notices[if (screen == Screen.Home) 0 else 3]); shown.frames(20)
                    shown.capture(File(dir, "$name-text$size-${screen.name.lowercase()}.png"))
                }
            }
        for ((name, size) in listOf("phone-390" to 1.3f, "tablet-portrait" to 1f)) NoticeStage(NoticeLayout.named(name)).use { shown ->
            shown.open(Screen.Home, size); shown.banner(true); shown.castTakenOver(); shown.frames(20)
            shown.capture(File(dir, "$name-text$size-cast.png"))
        }
    }

    private companion object {
        const val LONG = "The downloaded copy of this episode is no longer on this device. Choose another source to download it again, or play it from your server."
    }
}
