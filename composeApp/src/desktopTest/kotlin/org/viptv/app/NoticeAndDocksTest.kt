package org.viptv.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.NoticeLayout.Kind
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestTimeout(240)
@RunWith(CaseRunner::class)
internal class NoticeAndDocksTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class Surface(val show: NoticeStage.() -> Unit, val hide: NoticeStage.() -> Unit, val bounds: NoticeStage.() -> Rect?,
        val card: Boolean = true, val delayed: Boolean = false, val leavesIn: Int = 1, val on: Set<Kind> = Kind.entries.toSet(),
        val screens: Set<Screen> = setOf(Screen.Home, Screen.Details)) {
        OfflineBanner({ banner(true) }, { banner(false) }, { bannerBounds() }, card = false),
        CastPlayer({ cast(true) }, { cast(false) }, { castMiniBounds() }, card = false, on = setOf(Kind.Touch, Kind.Web)),
        UpdateAvailable({ update(downloading = false) }, { updateGone() }, { tagged("app-update-banner", "app-update-prompt") }, delayed = true, leavesIn = 2),
        UpdateDownload({ update(downloading = true) }, { updateGone() }, { tagged("app-update-banner", "app-update-prompt") }, delayed = true, leavesIn = 2),
        Updated({ updated() }, { updateGone() }, { tagged("app-updated-notice") }, leavesIn = 2),
        Crash({ crash(true) }, { crash(false) }, { tagged("crash-report-banner", "crash-report-prompt") }, delayed = true, leavesIn = 2, screens = setOf(Screen.Home)),
        CastMessage({ castTakenOver() }, { castMessageGone() }, { castToastBounds() }, on = setOf(Kind.Touch, Kind.Web)),
        FindingSource({ findingSource(true) }, { findingSource(false) }, { tagged("source-reuse-notice") }),
    }

    private val together = Surface.entries.map { listOf(it) } + listOf(emptyList(),
        listOf(Surface.OfflineBanner, Surface.CastPlayer), listOf(Surface.CastPlayer, Surface.UpdateDownload),
        listOf(Surface.OfflineBanner, Surface.CastMessage), listOf(Surface.CastPlayer, Surface.Crash), listOf(Surface.CastPlayer, Surface.FindingSource),
        listOf(Surface.Crash, Surface.UpdateAvailable), listOf(Surface.OfflineBanner, Surface.CastPlayer, Surface.Crash))
    private val notices = listOf(AppNotice("Needs the server to convert it, so it can't be saved to this device.", serial = 1),
        AppNotice(REMOVED_FROM_CONTINUE, NoticeAction.Undo, 2), AppNotice("New recovery code saved. Your old code no longer works.", serial = 3),
        AppNotice(ADDED_TO_MY_LIST, serial = 4), AppNotice(LONGER_THAN_ANY, NoticeAction.Undo, 5))

    private val NoticeLayout.floor get() = (height - bottom).toFloat()
    private fun Rect.meets(other: Rect) = overlaps(other.deflate(.5f))
    private fun NoticeStage.bars() = listOfNotNull(bannerBounds()?.let { "offline banner" to it }, castMiniBounds()?.let { "cast player" to it },
        layout.tabBar(screen)?.let { "tab bar" to it }) + railControls().map { "rail" to it }

    private fun NoticeStage.room(taken: List<Rect>): Float {
        val edges = (taken.flatMap { listOf(it.top, it.bottom) } + layout.top.toFloat() + layout.floor).filter { it in layout.top.toFloat()..layout.floor }.sorted()
        return edges.zipWithNext().filter { (from, to) -> taken.none { it.top < to - .5f && it.bottom > from + .5f } }.maxOfOrNull { (from, to) -> to - from } ?: 0f
    }

    private fun TextLayoutResult.cut() = hasVisualOverflow || (lineCount > 0 && isLineEllipsized(lineCount - 1))
    private fun TextLayoutResult.needs(gap: Float) = leastHeight() + 2 * 2f + 2 * gap
    private fun TextLayoutResult.leastHeight() = TextMeasurer(layoutInput.fontFamilyResolver, Density(1f), layoutInput.layoutDirection)
        .measure(layoutInput.text, layoutInput.style.copy(fontSize = 14.sp), constraints = Constraints(maxWidth = size.width)).size.height

    private fun NoticeStage.problems(shown: List<Surface>, notice: AppNotice): List<String> {
        val step = "${shown.joinToString("+")} with \"${notice.text.take(24)}\""
        val at = noticeBounds() ?: return listOf("$name, $step: no notice")
        val text = messageIn("notice-toast") ?: return listOf("$name, $step: no text")
        val cards = shown.filter { it.card }.map { it.name to (it.bounds(this) ?: return listOf("$name, $step: no $it")) }
        val bars = bars()
        val docked = (bars + cards).filter { it.first != "rail" }
        val free = room(docked.map { it.second })
        val television = layout.kind == Kind.Television
        val gap = if (television) 20f else 4f
        val avoided = if (!television && free < 24f + 2 * gap) cards else bars + cards
        val needs = if (television) 0f else text.needs(gap)
        val found = avoided.filter { at.meets(it.second) }.map { (which, dock) -> "covers the $which: $at over $dock" } +
            docked.filter { it in avoided && !at.meets(it.second) && at.inflate(gap - .5f).overlaps(it.second) }
                .map { (which, dock) -> "touches the $which: $at by $dock" } +
            listOfNotNull(
                "leaves the page: $at".takeIf { at.bottom > layout.floor + .5f || at.top < layout.top - .5f || at.left < layout.left || at.right > layout.width },
                "has no height: $at".takeIf { at.height < 20f },
                "is cut at $at with $free free for $needs, between $docked".takeIf { notice.text != LONGER_THAN_ANY && text.cut() && free >= needs }) +
            listOfNotNull(messageIn("cast-notice-toast")).filter { cast ->
                cast.cut() && room(docked.filter { it.first != Surface.CastMessage.name }.map { it.second }) >= cast.needs(gap)
            }.map { "cuts the cast message between $docked" } +
            cards.flatMap { (which, card) ->
                val others = docked.filter { it.first != which }
                val left = room(others.map { it.second })
                others.filter { card.meets(it.second) && left >= card.height + 2 * gap }.map { "$which $card covers the ${it.first} ${it.second} with $left free" }
            }
        return found.map { "$name, $step: $it" }
    }

    private fun NoticeStage.comesAndGoes(shown: List<Surface>, alone: Rect): List<String> {
        shown.forEach { it.show(this) }
        frames(if (layout.kind == Kind.Television && shown.any { it.delayed }) 2 else 1)
        val covered = problems(shown, notices[0]) + notices.drop(1).flatMap { notice(it); frames(1); problems(shown, it) }
        notice(notices[0]); frames(1)
        shown.forEach { it.hide(this) }; frames(shown.maxOfOrNull { it.leavesIn } ?: 1)
        return covered + shown.filter { it.bounds(this) != null }.map { "$name: $it stays" } +
            listOfNotNull("$name: after $shown the notice is at ${noticeBounds()}, not back at $alone".takeIf { noticeBounds() != alone })
    }

    class Place(val layout: NoticeLayout, val screen: Screen, val textSize: Float) {
        override fun toString() = "$screen on ${layout.name} at text $textSize"
    }

    private fun places(on: (NoticeLayout) -> Boolean) = NoticeLayout.all.filter(on).flatMap { layout ->
        layout.textSizes.flatMap { size -> listOf(Screen.Home, Screen.Details).map { Place(layout, it, size) } }
    }
    private val phones = places { it.kind == Kind.Touch && minOf(it.width, it.height) < 600 }
    private val tablets = places { it.kind == Kind.Touch && minOf(it.width, it.height) >= 600 }
    private val desktopAndWeb = places { it.kind == Kind.Desktop || it.kind == Kind.Web }
    private val television = places { it.kind == Kind.Television }

    private fun noticesCoverNothing(place: Place) = NoticeStage(place.layout, deterministicImages).use { stage ->
        val possible = together.filter { shown ->
            shown.all { place.layout.kind in it.on && place.screen in it.screens } && (place.layout.kind != Kind.Television || shown.count { it.card } < 2)
        }
        stage.open(place.screen, place.textSize); stage.notice(notices[0]); stage.frames(1)
        val alone = assertNotNull(stage.noticeBounds())
        val problems = possible.flatMap { stage.comesAndGoes(it, alone) }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "${problems.size} problems:\n"))
    }

    @Test @Each("phones") fun aNoticeCoversNothingDockedOnAPhone(place: Place) = noticesCoverNothing(place)
    @Test @Each("tablets") fun aNoticeCoversNothingDockedOnATablet(place: Place) = noticesCoverNothing(place)
    @Test @Each("desktopAndWeb") fun aNoticeCoversNothingDockedOnDesktopOrWeb(place: Place) = noticesCoverNothing(place)
    @Test @Each("television") fun aNoticeCoversNothingDockedOnTv(place: Place) = noticesCoverNothing(place)

    @Test fun aNoticeStaysClearOfTheCastPlayerWhileTheTabBarHidesAndReturns() {
        val problems = NoticeLayout.all.filter { it.kind == Kind.Touch }.flatMap { layout -> NoticeStage(layout, deterministicImages).use { stage ->
            stage.open(Screen.Home, 1f); stage.cast(true); stage.notice(notices[0]); stage.frames(2)
            listOf(4f, -4f).flatMap { by -> (1..20).flatMap { frame ->
                stage.scroll(by); stage.frames(1)
                val notice = assertNotNull(stage.noticeBounds())
                val cast = assertNotNull(stage.castMiniBounds())
                listOfNotNull("${stage.name}, scroll $by frame $frame: $notice over $cast".takeIf { notice.meets(cast) })
            } }
        } }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "${problems.size} problems:\n"))
    }

    @Test fun capturesNoticesAroundTheDocks() {
        val dir = System.getenv("VIPTV_NOTICE_CAPTURE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val still = listOf(Triple("phone-390", 1f, listOf(Surface.CastPlayer)), Triple("phone-390", 2f, listOf(Surface.OfflineBanner, Surface.CastPlayer)),
            Triple("phone-360", 2f, listOf(Surface.OfflineBanner, Surface.CastPlayer)), Triple("phone-390", 1f, listOf(Surface.CastPlayer, Surface.UpdateDownload)),
            Triple("phone-390", 1f, listOf(Surface.CastPlayer, Surface.Crash)), Triple("phone-390", 1f, listOf(Surface.CastPlayer, Surface.FindingSource)),
            Triple("phone-landscape-small", 2f, emptyList()), Triple("phone-landscape-small", 2f, listOf(Surface.CastPlayer)),
            Triple("phone-landscape-small", 2f, listOf(Surface.OfflineBanner)), Triple("phone-landscape-small", 2f, listOf(Surface.UpdateAvailable)),
            Triple("tablet-landscape", 1f, listOf(Surface.CastPlayer)), Triple("tablet-portrait", 1f, listOf(Surface.CastPlayer, Surface.UpdateAvailable)),
            Triple("desktop-1280", 1f, listOf(Surface.UpdateAvailable)), Triple("desktop-smallest", 1f, listOf(Surface.UpdateAvailable)),
            Triple("web-1280", 1f, listOf(Surface.CastPlayer)), Triple("web-390", 1f, listOf(Surface.CastPlayer)),
            Triple("tv", 1f, listOf(Surface.UpdateAvailable)), Triple("tv", 1f, listOf(Surface.Crash)), Triple("tv", 1.3f, listOf(Surface.OfflineBanner)))
        for ((name, size, shown) in still) NoticeStage(NoticeLayout.named(name), deterministicImages).use { stage ->
            stage.open(Screen.Home, size); shown.forEach { it.show(stage) }; stage.notice(notices[0]); stage.frames(20)
            stage.capture(File(dir, "${name}_text${size}_${shown.joinToString("-").ifEmpty { "alone" }}.png"))
        }
        for (name in listOf("phone-390", "tablet-landscape")) NoticeStage(NoticeLayout.named(name), deterministicImages).use { stage ->
            stage.open(Screen.Home, 1f); stage.cast(true); stage.frames(20)
            stage.capture(File(dir, "sequence_${name}_1-playing.png"))
            stage.notice(notices[1]); stage.capture(File(dir, "sequence_${name}_2-notice-first-frame.png"))
            stage.cast(false); stage.capture(File(dir, "sequence_${name}_3-cast-stops.png"))
            stage.cast(true); stage.capture(File(dir, "sequence_${name}_4-cast-returns.png"))
            stage.notice(null); stage.capture(File(dir, "sequence_${name}_5-notice-gone.png"))
        }
    }

    private companion object {
        const val LONGER_THAN_ANY = "The downloaded copy of this episode is no longer on this device. Choose another source to download it again, or play it from your server."
    }
}
