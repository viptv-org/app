package org.viptv.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.cast.CastEvent
import org.viptv.app.cast.CastTarget
import org.viptv.app.components.phoneTabDestinations
import org.viptv.app.features.downloads.DOWNLOADS_TITLE
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.CHANGE_SERVER
import org.viptv.app.state.OFFLINE_CHECKING
import org.viptv.app.state.OFFLINE_RETRY
import org.viptv.app.state.OfflineCause
import org.viptv.app.state.Screen
import org.viptv.app.state.offlineMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestTimeout(240)
@RunWith(CaseRunner::class)
class DockedBarsTextTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val phones = listOf("phone-390", "phone-360", "phone-landscape-small")
    private val textSizes = listOf(1f, 1.3f, 1.5f, 2f)

    private class Situation(val name: String, val says: List<String>, val show: NoticeStage.() -> Unit)

    private val film = CastTarget(PreviewData.home.rows.first().cards.first())
    private val longTitle = film.copy(card = film.card.copy(title = "The Extraordinary Voyages of the Lighthouse Keeper's Daughters"))
    private val channel = CastTarget(film.card.copy(title = "Harbour News"), channelId = "12", number = "12")
    private val offlineSays = listOf(offlineMessage(OfflineCause.NoNetwork, true), DOWNLOADS_TITLE)

    private val situations = listOf(
        Situation("nothing docked", emptyList()) {},
        Situation("offline", offlineSays + OFFLINE_RETRY) { banner(true) },
        Situation("offline, checking", offlineSays + OFFLINE_CHECKING) { banner(true); retrying(true) },
        Situation("server unreachable", listOf(offlineMessage(OfflineCause.ServerUnreachable, true), OFFLINE_RETRY, DOWNLOADS_TITLE, CHANGE_SERVER)) { banner(true); serverUnreachable() },
        Situation("cast preparing", listOf(film.heading, "Preparing on TV")) { cast(true, film) },
        Situation("casting a film", listOf(film.heading, "Casting to Living Room TV")) { cast(true, film); castHears(CastEvent.FirstFrame(null)) },
        Situation("casting a long title", listOf(longTitle.heading, "Casting to Living Room TV")) { cast(true, longTitle); castHears(CastEvent.FirstFrame(null)) },
        Situation("casting a channel", listOf(channel.heading, "Casting to Living Room TV")) { cast(true, channel); castHears(CastEvent.FirstFrame(null)) },
        Situation("cast disconnected", listOf(film.heading, "Disconnected from Living Room TV")) { cast(true, film); castHears(CastEvent.Lost(otherSender = false)) },
        Situation("offline and casting", offlineSays + OFFLINE_RETRY + film.heading + "Casting to Living Room TV") {
            banner(true); cast(true, film); castHears(CastEvent.FirstFrame(null))
        })

    private val TextLayoutResult.cut get() = multiParagraph.didExceedMaxLines || (0 until lineCount).any(::isLineEllipsized)
    private fun NoticeStage.BarText.brokenWord() = (0 until layout.lineCount - 1).map(layout::getLineEnd).firstOrNull { text[it - 1].isLetter() && text[it].isLetter() }
    private val TextLayoutResult.wide get() = (0 until lineCount).maxOf { getLineRight(it) } - (0 until lineCount).minOf { getLineLeft(it) }

    private fun NoticeStage.open(textSize: Float, situation: Situation): List<NoticeStage.Bar> {
        castMessageGone(); banner(false); retrying(false)
        open(Screen.Home, textSize)
        situation.show(this)
        frames(3)
        return dockedBars()
    }

    private fun problems(layout: NoticeLayout, textSize: Float, situation: Situation, bars: List<NoticeStage.Bar>): List<String> {
        val where = "${layout.name} at text $textSize, ${situation.name}"
        val tabs = if (layout.tabBar(Screen.Home) != null) phoneTabDestinations.map { it.label } else emptyList()
        val mayEndInEllipsis = if (textSize == 1f) situation.says - offlineSays else listOf(longTitle.heading)
        val tabBar = bars.firstOrNull { bar -> bar.texts.any { it.text in tabs } }
        val texts = bars.flatMap { it.texts }
        val expected = situation.says + tabs
        return (expected - texts.map { it.text }.toSet()).map { "$where: no \"$it\" in any bar" } +
            texts.flatMap { shown -> listOfNotNull(
                "is cut".takeIf { shown.text !in mayEndInEllipsis && shown.layout.cut },
                "breaks inside a word".takeIf { shown.brokenWord() != null },
                "has a cut line: ${shown.layout.multiParagraph.height} in ${shown.layout.size.height}"
                    .takeIf { shown.layout.multiParagraph.height > shown.layout.size.height + 1f },
                "is clipped: ${shown.seen} of ${shown.bounds}".takeIf { shown.seen != shown.bounds },
                "is wider than its place: ${shown.layout.wide} in ${shown.layout.size.width}".takeIf { shown.layout.wide > shown.layout.size.width + 1f },
                "reaches the edge of its control: ${shown.layout.wide} in ${shown.control?.width}".takeIf { shown.control != null && shown.layout.wide > shown.control.width - 8f },
            ).map { "$where: \"${shown.text}\" $it" } } +
            bars.flatMap { bar -> bar.texts.filter { it.bounds.top < bar.bounds.top - .5f || it.bounds.bottom > bar.bounds.bottom + .5f }
                .map { "$where: \"${it.text}\" at ${it.bounds} leaves its bar ${bar.bounds}" } } +
            (bars - tabBar).filterNotNull().flatMap { it.texts }.filter { tabBar != null && it.bounds.overlaps(tabBar.bounds.deflate(.5f)) }
                .map { "$where: \"${it.text}\" at ${it.bounds} is under the tab bar" } +
            (bars - tabBar).filterNotNull().let { rest -> rest.flatMapIndexed { index, one -> rest.drop(index + 1).filter { it.bounds.overlaps(one.bounds.deflate(.5f)) }
                .map { "$where: bar ${one.bounds} overlaps bar ${it.bounds}" } } } +
            texts.flatMapIndexed { index, one -> texts.drop(index + 1).filter { it.bounds.overlaps(one.bounds.deflate(.5f)) }
                .map { "$where: \"${one.text}\" ${one.bounds} overlaps \"${it.text}\" ${it.bounds}" } }
    }

    @Test @Each("phones") fun noDockedBarCutsItsTextAtAnyTextSize(phone: String) {
        val layout = NoticeLayout.named(phone)
        val problems = NoticeStage(layout, deterministicImages).use { stage ->
            textSizes.flatMap { size -> situations.flatMap { problems(layout, size, it, stage.open(size, it)) } }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "${problems.size} problems:\n"))
    }

    @Test @Each("phones") fun thePageEndsAboveTheCastPlayer(phone: String) {
        val casting = situations.filter { it.name == "casting a film" || it.name == "casting a long title" }
        val problems = NoticeStage(NoticeLayout.named(phone), deterministicImages).use { stage ->
            listOf(Screen.Home, Screen.Details).flatMap { screen -> textSizes.flatMap { size -> casting.mapNotNull { situation ->
                stage.castMessageGone()
                stage.open(screen, size)
                situation.show(stage)
                stage.frames(3)
                val player = assertNotNull(stage.castMiniBounds()).top
                repeat(10) { stage.scroll(100f); stage.frames(2) }
                stage.frames(20)
                val end = stage.lowestOnThePage()
                "${stage.name}, ${situation.name}: the page ends at $end, the cast player starts at $player".takeIf { end > player + .5f || end < player - 160f }
            } } }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "${problems.size} problems:\n"))
    }

    @Test @Each("phones") fun theCastPlayerKeepsRoomAroundItsText(phone: String) {
        val layout = NoticeLayout.named(phone)
        NoticeStage(layout, deterministicImages).use { stage ->
            for (size in textSizes) for (situation in situations.filter { film.heading in it.says || longTitle.heading in it.says }) {
                val bars = stage.open(size, situation)
                val player = bars.first { bar -> bar.texts.any { it.text == situation.says.last() } }
                val end = layout.tabBar(Screen.Home)?.top ?: (player.bounds.bottom - layout.bottom)
                val above = player.texts.minOf { it.bounds.top } - player.bounds.top
                val below = end - player.texts.maxOf { it.bounds.bottom }
                assertTrue(above >= 12f && below >= 12f, "${stage.name}, ${situation.name}: $above above the text, $below under it")
            }
        }
    }

    @Test @Each("phones") fun theOfflineBannerStaysPutWhileItChecks(phone: String) {
        val offline = situations.filter { it.name == "offline" || it.name == "server unreachable" }
        NoticeStage(NoticeLayout.named(phone), deterministicImages).use { stage ->
            for (size in textSizes) for (situation in offline) {
                stage.open(size, situation)
                val before = assertNotNull(stage.bannerBounds())
                stage.retrying(true); stage.frames(1)
                assertEquals(before, stage.bannerBounds(), "${stage.name}, ${situation.name}")
            }
        }
    }

    @Test @Each("phones") fun aTitleThatIsTooLongShowsNoLessThanAtTextSizeOne(phone: String) {
        val layout = NoticeLayout.named(phone)
        val casting = situations.first { it.name == "casting a long title" }
        NoticeStage(layout, deterministicImages).use { stage ->
            val seen = textSizes.map { size ->
                val title = stage.open(size, casting).flatMap { it.texts }.first { it.text == longTitle.heading }.layout
                val last = title.lineCount - 1
                title.getOffsetForPosition(Offset(title.getLineRight(last), (title.getLineTop(last) + title.getLineBottom(last)) / 2))
            }
            assertTrue(seen.all { it >= seen.first() - 3 }, "${layout.name}: characters shown at $textSizes: $seen")
        }
    }

    @Test @Each("phones") fun aTitleThatDoesNotFitNeverGrowsAtASmallTextSize(phone: String) {
        val layout = NoticeLayout.named(phone)
        NoticeStage(layout, deterministicImages).use { stage ->
            val shown = stage.open(.85f, situations.first { it.name == "casting a long title" }).flatMap { it.texts }.first { it.text == longTitle.heading }
            assertEquals(15f, shown.layout.layoutInput.style.fontSize.value, .01f, stage.name)
        }
    }
}
