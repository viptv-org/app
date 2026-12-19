@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.TvCalendarRow
import org.viptv.app.features.details.TvEpisodeCard
import org.viptv.app.features.home.MediaCard
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveGuideChannelCell
import org.viptv.app.features.live.LiveGuideMark
import org.viptv.app.features.live.LiveGuideProgrammeBlock
import org.viptv.app.features.live.LiveGuideRowHeight
import org.viptv.app.features.live.LiveGuideType
import org.viptv.app.features.live.LivePreview
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.live.LiveSurfChannel
import org.viptv.app.features.live.LocalLiveGuideType
import org.viptv.app.features.live.TvChannelBanner
import org.viptv.app.features.player.StartupProgressScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.TvPlayerBuffer
import org.viptv.app.features.player.TvPlayerControls
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerState
import org.viptv.app.features.search.TvSearchChannel
import org.viptv.app.features.sources.TvSourceInfo
import org.viptv.app.features.sources.TvSourceRow
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.StartupProgress
import org.viptv.app.state.StartupStage
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import androidx.compose.ui.unit.sp

@TestTimeout(300)
class TvLongNamesUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Case(val name: String, val focus: Boolean, val content: @Composable BoxScope.(FocusRequester) -> Unit)

    private val origin = 1_796_869_800_000L
    private val nowMillis = origin + 24 * 60_000L
    private val longChannel = "Sky Sports Main Event Ultra HD Premier League Extra Channel"
    private val longProgramme = "Premier League Live: Manchester United versus Tottenham Hotspur from Old Trafford"
    private val longTitle = "The Extraordinarily Long Adventures of a Title That Never Ends In Any Reasonable Width"
    private val longEpisode = "A Very Long Episode Title That Keeps Going Well Past the Card Edge"
    private val longSource = "Torrentio Premium Debrid Cached Ultra Remux Collection Provider"

    private fun card(id: String, title: String, subtitle: String? = null, type: String = "movie") =
        Card(MediaIdentity(id, type, emptyList()), provider_id = "conn", title = title, subtitle = subtitle, badges = emptyList())

    private fun guideChannel(name: String) = LiveChannel(card("ch-1", name, type = "channel"), number = "101", category = "Sports and Entertainment Worldwide Network")

    private fun surf(number: Long, name: String) = LiveSurfChannel(
        org.viptv.engine.wire.LiveChannel("ch-$number", "conn", card("ch-$number", name, type = "channel"), group_name = "Sports"), number)

    private val bannerProgrammes = listOf(
        org.viptv.engine.wire.LiveProgram("p", longProgramme, start_millis = origin - 20 * 60_000L, end_millis = origin + 100 * 60_000L),
        org.viptv.engine.wire.LiveProgram("n", "Match of the Day Extended Highlights and Analysis Special", start_millis = origin + 100 * 60_000L, end_millis = origin + 160 * 60_000L))

    @Composable private fun LiveCanvas(content: @Composable () -> Unit) {
        val outer = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(outer.density * S, outer.fontScale), LocalLiveGuideType provides LiveGuideType.Tv, content = content)
    }

    private val surfaces: List<Case> = listOf(
        Case("guide-channel", focus = false) {
            LiveCanvas {
                LiveGuideChannelCell(guideChannel(longChannel), LiveGuideMark.Lit, Modifier.padding(96.dp), onClick = {})
            }
        },
        Case("guide-programme", focus = false) {
            LiveCanvas {
                LiveGuideProgrammeBlock(LiveProgram("p", longProgramme, 0, 60), LiveGuideMark.Lit, onNow = true,
                    Modifier.padding(96.dp).width(420.dp).height(LiveGuideRowHeight), onClick = {})
            }
        },
        Case("live-preview", focus = false) {
            LiveCanvas {
                Box(Modifier.padding(96.dp).width(900.dp)) {
                    LivePreview(guideChannel(longChannel), LiveProgram("p", longProgramme, 0, 600), 30, phone = false, watch = {}, favourite = null)
                }
            }
        },
        Case("channel-banner", focus = false) {
            TvChannelBanner(surf(145, longChannel), surf(802, "TSN+ 7 · 2026 Global Lacrosse Games: Canada vs USA"),
                bannerProgrammes, nowMillis, S, Modifier.align(Alignment.BottomCenter))
        },
        Case("calendar-row", focus = true) { requester ->
            Box(Modifier.padding(48.dp).width(550.dp)) {
                TvCalendarRow(CalendarEntry("c", "Mon", "9:00 PM", card("s", longTitle, type = "series"), subtitle = "S2 E4 · $longEpisode"),
                    S, selected = false, first = requester, up = null, right = remember { FocusRequester() }, focus = {}, open = {}, nowMillis = nowMillis)
            }
        },
        Case("search-card", focus = true) { requester ->
            Box(Modifier.padding(48.dp)) {
                MediaCard(card("m", longTitle, subtitle = "2026 · A subtitle long enough to need the marquee too"), (212 * S).toInt(), portrait = true, showLabels = true, labelScale = S * 1.7f, open = {},
                    modifier = Modifier.focusRequester(requester))
            }
        },
        Case("search-channel", focus = true) { requester ->
            Box(Modifier.padding(48.dp).focusRequester(requester)) {
                TvSearchChannel(card("ch", longChannel, subtitle = longProgramme, type = "channel"), S, open = {})
            }
        },
        Case("player-controls", focus = true) { requester ->
            val state = remember { TvPlayerState(null, emptyList(), TvPlayerScene.Controls, card("t", longTitle, subtitle = "S2 E4 · $longEpisode", type = "series")) }
            TvPlayerControls(state, card("t", longTitle, subtitle = "S2 E4 · $longEpisode", type = "series"),
                TvPlaybackExtras(sourceQuality = "2160p Dolby Vision HDR10+ Atmos Remux", endTime = "11:42 PM", nextEpisode = card("e5", longEpisode, type = "series")), S,
                remember { FocusRequester() }, remember { FocusRequester() }, requester, paused = false, toggle = {}, previewCommand = null,
                chooseSources = {}, playEpisode = {})
        },
        Case("player-startup", focus = false) {
            StartupProgressScreen(StartupProgress(StartupStage.entries.first(), .4f, "Finding the best source for $longTitle"), card("t", longTitle),
                artWidth = 640.dp * S, artMaxHeight = 420.dp * S, titleSize = (44 * S).sp, statusSize = (30 * S).sp, statusGap = 56.dp * S, backdrop = true, cancelHint = true)
        },
        Case("player-buffer", focus = false) {
            TvPlayerBuffer(card("t", longTitle), TvPlaybackExtras(sourceLabel = longSource, sourceQuality = "2160p"), S)
        },
        Case("episode-card", focus = true) { requester ->
            Box(Modifier.padding(48.dp)) {
                TvEpisodeCard(card("e", longEpisode, type = "series"), S, {}, {}, requester, remember { FocusRequester() })
            }
        },
        Case("source-row", focus = true) { requester ->
            Box(Modifier.padding(48.dp).width(700.dp)) {
                TvSourceRow(SourceCandidate("s1", "addon:1", longSource, detail = "[Torrentio] 4K", quality_height = 2160,
                    presentation = SourcePresentation(provider_name = longSource, source_id = "Torrentio")), TvSourceInfo("2160p"), S, requester, true, {})
            }
        },
    )

    private fun scene(surface: Case, reduced: Boolean): ImageComposeScene = ImageComposeScene(1920, 1080, Density(2f)) {
        ViptvTheme(television = true) {
            CompositionLocalProvider(LocalReducedMotion provides reduced) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    Box(Modifier.fillMaxSize()) {
                        val requester = remember { FocusRequester() }
                        surface.content(this, requester)
                        if (surface.focus) LaunchedEffect(Unit) { requester.requestFocus() }
                    }
                }
            }
        }
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun texts(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
        .filter { it.config.contains(SemanticsProperties.Text) && it.config.contains(SemanticsActions.GetTextLayoutResult) }
    private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
    private fun SemanticsNode.layout(): TextLayoutResult? = mutableListOf<TextLayoutResult>().also { config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.singleOrNull()
    private fun TextLayoutResult.ellipsized() = (0 until lineCount).any { isLineEllipsized(it) } || multiParagraph.didExceedMaxLines

    private fun Bitmap.differs(other: Bitmap, area: Rect): Boolean {
        for (y in ceil(area.top).toInt().coerceAtLeast(0) until floor(area.bottom).toInt().coerceAtMost(height))
            for (x in ceil(area.left).toInt().coerceAtLeast(0) until floor(area.right).toInt().coerceAtMost(width))
                if (getColor(x, y) != other.getColor(x, y)) return true
        return false
    }

    private fun shot(scene: ImageComposeScene, nanos: Long, name: String? = null): Bitmap = scene.render(nanos).use { image ->
        val dir = System.getenv("VIPTV_LONG_NAMES_CAPTURE")
        if (dir != null && name != null) image.encodeToData()!!.use { File(dir).apply { mkdirs() }.resolve("$name.png").writeBytes(it.bytes) }
        Bitmap.makeFromImage(image)
    }

    private fun settle(scene: ImageComposeScene) { var t = 0L; repeat(30) { scene.render(t).close(); t += FRAME } }

    @Test fun everyTruncatedTvNameReadsInFullWhileFocused() {
        val failures = mutableListOf<String>()
        for (surface in surfaces) {
            val scene = scene(surface, reduced = false)
            try {
                settle(scene)
                val early = shot(scene, MARQUEE_EARLY, "${surface.name}-tv-1920")
                val late = shot(scene, MARQUEE_LATE, "${surface.name}-tv-1920-scrolled")
                val nodes = texts(scene)
                if (nodes.isEmpty()) failures += "${surface.name}: rendered no text"
                for (node in nodes) {
                    val layout = node.layout()?.takeIf { it.layoutInput.maxLines == 1 } ?: continue
                    val name = "${surface.name}: \"${node.label().take(40)}\""
                    if (layout.ellipsized()) { failures += "$name ends in an ellipsis and never reads in full"; continue }
                    val clipped = layout.lineCount == 1 && node.boundsInRoot.width > 0f && layout.multiParagraph.intrinsics.maxIntrinsicWidth > node.boundsInRoot.width + 1f
                    if (clipped && !early.differs(late, node.boundsInRoot)) failures += "$name is cut off and does not scroll"
                }
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun reducedMotionKeepsEveryNameStill() {
        val failures = mutableListOf<String>()
        for (surface in surfaces) {
            val scene = scene(surface, reduced = true)
            try {
                settle(scene)
                val early = shot(scene, MARQUEE_EARLY)
                val late = shot(scene, MARQUEE_LATE)
                for (node in texts(scene)) if (early.differs(late, node.boundsInRoot))
                    failures += "${surface.name}: \"${node.label().take(40)}\" moves under reduced motion"
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private companion object {
        const val S = .5f
        const val FRAME = 16_666_667L
        const val MARQUEE_EARLY = 3_000_000_000L
        const val MARQUEE_LATE = 4_500_000_000L
    }
}
