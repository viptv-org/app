package org.viptv.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import org.junit.Rule
import org.viptv.app.NoticeLayout.Kind
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestTimeout(240)
class NoticeAndDocksTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class Surface(val show: NoticeStage.() -> Unit, val hide: (NoticeStage.() -> Unit)?, val bounds: NoticeStage.() -> Rect?,
        val card: Boolean = true, val popup: Boolean = false, val on: Set<Kind> = Kind.entries.toSet(), val screens: Set<Screen> = setOf(Screen.Home, Screen.Details)) {
        OfflineBanner({ banner(true) }, { banner(false) }, { bannerBounds() }, card = false, on = setOf(Kind.Touch, Kind.Web, Kind.Television)),
        CastPlayer({ cast(true) }, { cast(false) }, { castMiniBounds() }, card = false, on = setOf(Kind.Touch, Kind.Web)),
        UpdateAvailable({ update(downloading = false) }, { updateGone() }, { tagged("app-update-banner", "app-update-prompt") }, popup = true),
        UpdateDownload({ update(downloading = true) }, { updateGone() }, { tagged("app-update-banner", "app-update-prompt") }, popup = true),
        Updated({ updated() }, null, { tagged("app-updated-notice") }),
        Crash({ crash(true) }, { crash(false) }, { tagged("crash-report-banner", "crash-report-prompt") }, screens = setOf(Screen.Home)),
        FindingSource({ findingSource(true) }, { findingSource(false) }, { tagged("source-reuse-notice") }),
    }

    private val together = Surface.entries.map { listOf(it) } + listOf(emptyList(),
        listOf(Surface.OfflineBanner, Surface.CastPlayer), listOf(Surface.CastPlayer, Surface.UpdateDownload),
        listOf(Surface.CastPlayer, Surface.Crash), listOf(Surface.CastPlayer, Surface.FindingSource),
        listOf(Surface.Crash, Surface.UpdateAvailable), listOf(Surface.OfflineBanner, Surface.CastPlayer, Surface.Crash))
    private val notices = listOf(AppNotice("Needs the server to convert it, so it can't be saved to this device.", serial = 1),
        AppNotice(REMOVED_FROM_CONTINUE, NoticeAction.Undo, 2), AppNotice("New recovery code saved. Your old code no longer works.", serial = 3),
        AppNotice(ADDED_TO_MY_LIST, serial = 4))

    private val NoticeLayout.floor get() = (height - bottom).toFloat()
    private fun Rect.meets(other: Rect) = overlaps(other.deflate(.5f))
    private fun NoticeStage.bars() = listOfNotNull(bannerBounds()?.let { "offline banner" to it }, castMiniBounds()?.let { "cast player" to it },
        layout.tabBar(screen)?.let { "tab bar" to it }) + railControls().map { "rail" to it }

    private fun NoticeStage.room(taken: List<Rect>): Float {
        val edges = (taken.flatMap { listOf(it.top, it.bottom) } + layout.top.toFloat() + layout.floor).filter { it in layout.top.toFloat()..layout.floor }.sorted()
        return edges.zipWithNext().filter { (from, to) -> taken.none { it.top < to - .5f && it.bottom > from + .5f } }.maxOfOrNull { (from, to) -> to - from } ?: 0f
    }

    private fun TextLayoutResult.cut() = hasVisualOverflow || (lineCount > 0 && isLineEllipsized(lineCount - 1))
    private fun TextLayoutResult.leastHeight() = TextMeasurer(layoutInput.fontFamilyResolver, Density(1f), layoutInput.layoutDirection)
        .measure(layoutInput.text, layoutInput.style.copy(fontSize = 14.sp), constraints = Constraints(maxWidth = size.width)).size.height

    private fun NoticeStage.problems(shown: List<Surface>, step: String): List<String> {
        val notice = noticeBounds() ?: return listOf("$name, $step: no notice")
        val text = noticeText() ?: return listOf("$name, $step: no text")
        val cards = shown.filter { it.card }.map { it.name to (it.bounds(this) ?: return listOf("$name, $step: no $it")) }
        val bars = bars()
        val docked = (bars + cards).filter { it.first != "rail" }
        val free = room(docked.map { it.second })
        val television = layout.kind == Kind.Television
        val gap = if (television) 20f else 4f
        val avoided = if (!television && free < 24f + 2 * gap) cards else bars + cards
        val needs = if (television) 0f else text.leastHeight() + 2 * 2f + 2 * gap
        val found = avoided.filter { notice.meets(it.second) }.map { (which, at) -> "covers the $which: $notice over $at" } +
            docked.filter { it in avoided && !notice.meets(it.second) && notice.inflate(gap - .5f).overlaps(it.second) }
                .map { (which, at) -> "touches the $which: $notice by $at" } +
            listOfNotNull(
                "leaves the page: $notice".takeIf { notice.bottom > layout.floor + .5f || notice.top < layout.top - .5f || notice.left < layout.left || notice.right > layout.width },
                "has no height: $notice".takeIf { notice.height < 20f },
                "is cut at $notice with $free free for $needs, between $docked".takeIf { text.cut() && free >= needs }) +
            cards.flatMap { (which, at) ->
                val others = docked.filter { it.first != which }
                val left = room(others.map { it.second })
                others.filter { at.meets(it.second) && left >= at.height + 2 * gap }.map { "$which $at covers the ${it.first} ${it.second} with $left free" }
            }
        return found.map { "$name, $step: $it" }
    }

    private fun everywhere(vararg kinds: Kind, check: NoticeStage.(List<Surface>) -> List<String>) {
        val problems = NoticeLayout.all.filter { it.kind in kinds }.flatMap { layout ->
            together.filter { shown -> shown.all { layout.kind in it.on } && (layout.kind != Kind.Television || shown.count { it.card } < 2) }.flatMap { shown -> NoticeStage(layout).use { stage ->
                layout.textSizes.flatMap { size -> listOf(Screen.Home, Screen.Details).filter { screen -> shown.all { screen in it.screens } }
                    .flatMap { screen -> stage.open(screen, size); stage.check(shown) } }
            } }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "${problems.size} problems:\n"))
    }

    private fun NoticeStage.coversNothing(shown: List<Surface>): List<String> {
        shown.forEach { it.show(this) }; frames(1)
        return notices.flatMap { notice(it); frames(1); problems(shown, "${shown.joinToString("+")} with notice ${it.serial}") }
            .also { shown.forEach { surface -> surface.hide?.invoke(this) } }
    }

    @Test fun aNoticeCoversNothingDockedOnAPhoneOrTablet() = everywhere(Kind.Touch) { coversNothing(it) }
    @Test fun aNoticeCoversNothingDockedOnDesktopWebOrTv() = everywhere(Kind.Desktop, Kind.Web, Kind.Television) { coversNothing(it) }

    @Test fun aNoticeMovesInTheFrameASurfaceArrivesOrLeavesAndGoesBack() = everywhere(*Kind.entries.toTypedArray()) { shown ->
        val surface = shown.singleOrNull()
        if (surface?.hide == null) emptyList() else {
            notice(notices[0]); frames(1)
            val alone = assertNotNull(noticeBounds())
            surface.show(this); frames(if (layout.kind == Kind.Television && surface.popup) 2 else 1)
            val found = problems(shown, "$surface arrives")
            surface.hide.invoke(this); frames(1)
            found + listOfNotNull("$name: $surface stays".takeIf { surface.bounds(this) != null },
                "$name: after $surface the notice is at ${noticeBounds()}, not back at $alone".takeIf { noticeBounds() != alone })
        }
    }

    @Test fun aNoticeStaysClearOfTheCastPlayerWhileTheTabBarHidesAndReturns() {
        val problems = NoticeLayout.all.filter { it.kind == Kind.Touch }.flatMap { layout -> NoticeStage(layout).use { stage ->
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
            Triple("tv", 1f, listOf(Surface.UpdateAvailable)), Triple("tv", 1f, listOf(Surface.Crash)))
        for ((name, size, shown) in still) NoticeStage(NoticeLayout.named(name)).use { stage ->
            stage.open(Screen.Home, size); shown.forEach { it.show(stage) }; stage.notice(notices[0]); stage.frames(20)
            stage.capture(File(dir, "${name}_text${size}_${shown.joinToString("-").ifEmpty { "alone" }}.png"))
        }
        for (name in listOf("phone-390", "tablet-landscape")) NoticeStage(NoticeLayout.named(name)).use { stage ->
            stage.open(Screen.Home, 1f); stage.cast(true); stage.frames(20)
            stage.capture(File(dir, "sequence_${name}_1-playing.png"))
            stage.notice(notices[1]); stage.capture(File(dir, "sequence_${name}_2-notice-first-frame.png"))
            stage.cast(false); stage.capture(File(dir, "sequence_${name}_3-cast-stops.png"))
            stage.cast(true); stage.capture(File(dir, "sequence_${name}_4-cast-returns.png"))
            stage.notice(null); stage.capture(File(dir, "sequence_${name}_5-notice-gone.png"))
        }
    }
}
