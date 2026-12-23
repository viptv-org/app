package org.viptv.app

import org.junit.Rule
import org.viptv.app.NoticeLayout.Kind
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestTimeout(180)
class NoticeAndOfflineBannerTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun theCastToastKeepsClearOfTheBannerToo() {
        val problems = NoticeLayout.all.filter { it.kind == Kind.Touch }.flatMap { layout -> NoticeStage(layout, deterministicImages).use { shown ->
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
        for (layout in NoticeLayout.all.filter { it.kind == Kind.Touch }) NoticeStage(layout, deterministicImages).use { shown ->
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
}
