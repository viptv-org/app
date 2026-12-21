package org.viptv.app.features.live

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Rule
import org.viptv.app.DeterministicImageLoaderRule
import org.viptv.app.UiThreadRule
import org.viptv.app.components.FavouriteStar
import org.viptv.app.components.OwnFocusTreatment
import org.viptv.app.components.pointerClickable
import org.viptv.app.renderUntil
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import kotlin.test.Test

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PhoneLiveColumnMockupTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val clock = run {
        val origin = java.time.LocalDate.of(2026, 12, 10).atTime(14, 30)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        LiveClock(originMillis = origin, nowMillis = origin + 24 * 60_000L)
    }

    private fun channel(
        id: String, number: String, name: String, detail: String, vararg programs: LiveProgram,
        displayName: String? = null, groupId: String? = null, emptySlot: Boolean = false, favorite: Boolean = false,
        quality: String? = null,
    ) = LiveChannel(
        card = Card(MediaIdentity(id, "live", emptyList()), provider_id = "xtream:1", title = name, badges = emptyList()),
        number = number, category = detail, programs = programs.toList(), id = id, groupId = groupId,
        favorite = favorite, emptySlot = emptySlot, displayName = displayName, qualityLabel = quality,
    )

    private val fixture = listOf(
        channel("cbs", "3625", "US (CBS 3625) | CBS News", "News",
            LiveProgram("daily", "The Daily Report", -30, 30, description = "Afternoon news desk."),
            LiveProgram("evening", "CBS Evening News", 30, 60, flag = "NEW", description = "Top stories of the day."),
            displayName = "CBS News", groupId = "news"),
        channel("msg", "3760", "MSG Sportsnet 2", "Sports", groupId = "sports", favorite = true, quality = "FHD"),
        channel("bbc", "3765", "BBC World News", "News",
            LiveProgram("bbc-world", "BBC World News", 15, 60, description = "Global headlines."), groupId = "news"),
        channel("nesn", "3778", "NESN", "Sports",
            LiveProgram("fame", "Outside the Fame", 0, 30, description = "Inside New England sports."),
            LiveProgram("pwhl", "PWHL Hockey : Seattle Torrent at San Jose Sea Lions", 30, 180, flag = "LIVE"), groupId = "sports"),
        channel("gap", "3790", "FOX Sports", "Sports",
            LiveProgram("floor", "The Floor", -30, 28), LiveProgram("beat", "99 to Beat", 30, 90), groupId = "sports"),
        channel("trail", "3810", "Local 5", "Boston, MA", LiveProgram("early", "Early Bulletin", 0, 30), groupId = "news"),
        channel("slot", "8221", "FloSports 517", "FloSports event", groupId = "sports", emptySlot = true),
        channel("espn", "3801", "ESPN", "Sports", LiveProgram("sc", "SportsCenter", -15, 45), groupId = "sports"),
        channel("cnn", "3630", "CNN International", "News", LiveProgram("cnn-news", "CNN Newsroom", 0, 60), groupId = "news"),
        channel("hbo", "4102", "HBO Family East", "Movies", LiveProgram("film", "Paddington 2", -40, 65), groupId = "movies"),
        channel("sky", "5011", "Sky Sports Premier League", "Sports", LiveProgram("pl", "Arsenal v Chelsea", 0, 110, flag = "LIVE"), groupId = "sports"),
        channel("nat", "4220", "Nat Geo Wild", "Documentary", LiveProgram("wild", "Dog: Impossible", -10, 50), groupId = "movies"),
        channel("tlc", "4231", "TLC", "Entertainment", LiveProgram("tlc1", "90 Day Fiancé", 0, 60), groupId = "movies"),
        channel("nbc", "3640", "NBC News NOW", "News", LiveProgram("nbcn", "Top Story", 0, 30), groupId = "news"),
    )

    private class Variant(val key: String, val title: String, val column: PhoneLiveColumn?)

    private val variants = listOf(
        Variant("current", "Current", null),
        Variant("A", "A · Slim 88", PhoneLiveColumn(88.dp, 104.dp, 52.dp, cell = { c, m, p, w, mod, tap -> SlimCell(c, m, p, w, mod, tap) },
            rowLabel = { c, w -> c.name.takeUnless { fits(it, 11.sp, w - 12.dp, 1) } })),
        Variant("B", "B · Name in row", PhoneLiveColumn(56.dp, 64.dp, 48.dp, header = "Ch", cell = { c, m, p, w, mod, tap -> LogoCell(c, m, p, w, mod, tap) },
            rowLabel = { c, _ -> listOfNotNull(c.name, c.qualityLabel).joinToString(" · ") })),
        Variant("C", "C · Single line", PhoneLiveColumn(110.dp, 150.dp, 48.dp, cell = { c, m, p, w, mod, tap -> LineCell(c, m, p, w, mod, tap) })),
        Variant("D", "D · Wrapped name", PhoneLiveColumn(96.dp, 128.dp, 56.dp, cell = { c, m, p, w, mod, tap -> WrapCell(c, m, p, w, mod, tap) },
            rowLabel = { c, w -> c.name.takeUnless { fits(it, 12.sp, w - 16.dp, 2) } })),
    )

    @Composable
    private fun fits(text: String, size: TextUnit, width: Dp, lines: Int): Boolean {
        val measurer = rememberTextMeasurer()
        val px = with(LocalDensity.current) { width.roundToPx() }
        val style = LocalTextStyle.current.merge(TextStyle(fontSize = size, fontWeight = FontWeight.SemiBold))
        val layout = measurer.measure(text, style, maxLines = lines, overflow = TextOverflow.Ellipsis,
            constraints = androidx.compose.ui.unit.Constraints(maxWidth = px))
        return !layout.hasVisualOverflow && (0 until layout.lineCount).none(layout::isLineEllipsized)
    }

    @Composable
    private fun Tile(channel: LiveChannel, mark: LiveGuideMark, width: Dp, modifier: Modifier, onClick: () -> Unit, content: @Composable BoxScope.() -> Unit) {
        val shape = RoundedCornerShape(8.dp)
        val description = listOfNotNull(channel.number, channel.name).joinToString(" ")
        OwnFocusTreatment {
            Box(modifier.width(width).fillMaxHeight().clip(shape)
                .background(if (mark == LiveGuideMark.Ringed) Palette.raised else Palette.surface)
                .then(if (mark == LiveGuideMark.Ringed) Modifier.border(1.5.dp, Palette.accent, shape) else Modifier)
                .semantics { contentDescription = description }
                .pointerClickable(shape = shape, onClick = onClick)) { content() }
        }
    }

    @Composable
    private fun Number(channel: LiveChannel, playing: Boolean) {
        channel.number?.let {
            Text(it, fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
                color = if (playing) TvGuidePlaying else Palette.secondary)
        }
    }

    @Composable
    private fun Marks(channel: LiveChannel) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (!channel.qualityLabel.isNullOrBlank()) Box(Modifier.size(5.dp).clip(CircleShape).background(Palette.body))
            if (channel.favorite) FavouriteStar(true, 9.dp, Palette.accent)
        }
    }

    @Composable
    private fun nameColor(channel: LiveChannel) = if (channel.isOffline() || channel.emptySlot) Palette.tertiary else Palette.text

    @Composable
    private fun SlimCell(channel: LiveChannel, mark: LiveGuideMark, playing: Boolean, width: Dp, modifier: Modifier, onClick: () -> Unit) =
        Tile(channel, mark, width, modifier, onClick) {
            Column(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    LiveGuideLogo(channel, 28.dp, 18.dp, 8.sp)
                    Number(channel, playing)
                    Spacer(Modifier.weight(1f))
                    Marks(channel)
                }
                Text(channel.name, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold, color = nameColor(channel),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

    @Composable
    private fun LogoCell(channel: LiveChannel, mark: LiveGuideMark, playing: Boolean, width: Dp, modifier: Modifier, onClick: () -> Unit) =
        Tile(channel, mark, width, modifier, onClick) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                LiveGuideLogo(channel, 40.dp, 24.dp, 9.sp)
                Number(channel, playing)
            }
            if (channel.favorite) FavouriteStar(true, 9.dp, Palette.accent, Modifier.align(Alignment.TopEnd).padding(3.dp))
        }

    @Composable
    private fun LineCell(channel: LiveChannel, mark: LiveGuideMark, playing: Boolean, width: Dp, modifier: Modifier, onClick: () -> Unit) =
        Tile(channel, mark, width, modifier, onClick) {
            Row(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Number(channel, playing)
                Text(channel.name, fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, color = nameColor(channel),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

    @Composable
    private fun WrapCell(channel: LiveChannel, mark: LiveGuideMark, playing: Boolean, width: Dp, modifier: Modifier, onClick: () -> Unit) =
        Tile(channel, mark, width, modifier, onClick) {
            Column(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Number(channel, playing)
                    Spacer(Modifier.weight(1f))
                    Marks(channel)
                }
                Text(channel.name, fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, color = nameColor(channel),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun unmerged(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }

    private fun readsInFull(node: SemanticsNode): Boolean {
        val layouts = mutableListOf<TextLayoutResult>()
        if (node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts) != true) return false
        val layout = layouts.single()
        return layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) >= text(node).length
    }

    @Test fun captureColumnVariantsWhenRequested() {
        val root = System.getenv("VIPTV_LIVE_COLUMN_MOCKUP_DIR")?.let(::File) ?: return
        val report = StringBuilder("variant\tsize\tcolumn\trow\tvisible\tgrid\tnames in full\tMSG Sportsnet 2\tFloSports 517\n")
        val names = fixture.map { it.name }
        for (variant in variants) for ((width, height) in listOf(390 to 844, 844 to 390, 360 to 800)) {
            var frame = 0L
            val scene = ImageComposeScene(width, height, Density(1f)) {
                ViptvTheme(false) {
                    CompositionLocalProvider(LocalLiveClock provides clock, LocalPhoneLiveColumn provides variant.column) {
                        Surface(Modifier.fillMaxSize(), color = Palette.background) {
                            LiveScreen(channels = fixture, television = false, start = 0, now = 24, watch = {},
                                groupLabels = mapOf("sports" to "Sports", "news" to "News", "movies" to "Movies"), groupChanged = {},
                                favoritesFilter = {}, searchChanged = {}, favoriteChanged = {}, organize = {})
                        }
                    }
                }
            }
            try {
                frame = scene.renderUntil(from = frame, what = "${variant.key} ${width}x$height") {
                    unmerged(scene).any { text(it) == (variant.column?.header ?: "Channel") }
                }
                repeat(10) { scene.render(frame++ * 16_666_667L).close() }
                val dir = File(root, variant.key).apply { mkdirs() }
                scene.render(frame++ * 16_666_667L).use { image ->
                    image.encodeToData()!!.use { File(dir, "${width}x$height.png").writeBytes(it.bytes) }
                }
                val cells = nodes(scene).filter { node ->
                    node.config.contains(SemanticsActions.OnClick) &&
                        node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> names.any { d.endsWith(" $it") } } == true
                }
                val column = cells.first().boundsInRoot
                fun whole(node: SemanticsNode) = node.boundsInRoot.height >= node.size.height - 0.5f && node.boundsInRoot.bottom <= height + 0.5f
                val visible = cells.count(::whole)
                val texts = unmerged(scene).filter { node -> names.any { text(node) == it || text(node).startsWith("$it · ") } }
                fun full(name: String) = texts.filter { text(it) == name || text(it).startsWith("$name · ") }.let { shown ->
                    when {
                        shown.isEmpty() -> "not shown"
                        shown.any { readsInFull(it) && it.boundsInRoot.left > column.right } -> "full (row label)"
                        shown.any(::readsInFull) -> "full"
                        else -> "ellipsized"
                    }
                }
                val shownNames = cells.filter(::whole).mapNotNull { cell ->
                    names.firstOrNull { cell.config[SemanticsProperties.ContentDescription].single().endsWith(" $it") }
                }
                val inFull = shownNames.count { full(it).startsWith("full") }
                report.append("${variant.key}\t${width}x$height\t${column.width.toInt()}\t${cells.map { it.size.height }.distinct().sorted().joinToString("/")}\t$visible\t" +
                    "${(width - column.right - 4f).toInt()}\t$inFull/${shownNames.size}\t${full("MSG Sportsnet 2")}\t${full("FloSports 517")}\n")
            } finally { scene.close() }
        }
        File(root, "metrics.tsv").writeText(report.toString())
    }
}
