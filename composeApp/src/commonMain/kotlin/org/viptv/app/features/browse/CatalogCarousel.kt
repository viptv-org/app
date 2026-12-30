package org.viptv.app.features.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import org.viptv.app.features.home.BufferedArtwork
import org.viptv.app.images.ImagePriority
import org.viptv.app.images.sizedArtwork
import org.viptv.app.state.saveTarget
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.*
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.theme.LocalShowRatings
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

enum class CatalogCarouselLayout { DoubleFeature, Lineup, Filmstrip }

@Composable
fun CatalogCarousel(
    layout: CatalogCarouselLayout,
    cards: List<Card>,
    selected: Int,
    select: (Int) -> Unit,
    play: (Card) -> Unit,
    save: (Card) -> Unit,
    details: (Card) -> Unit,
    isSaved: (Card) -> Boolean,
    modifier: Modifier = Modifier,
    heading: String = "Featured",
    entry: FocusRequester? = null,
    requestFocus: Boolean = false,
    onFocusChanged: (Boolean) -> Unit = {},
    above: FocusRequester? = null,
    toGrid: (() -> Unit)? = null,
    selectedDetails: Card? = null,
    loadArtwork: Boolean = true,
) {
    if (cards.isEmpty()) return
    val index = selected.coerceIn(cards.indices)
    val card = cards[index]
    val start = (index - 2).coerceIn(0, (cards.size - 5).coerceAtLeast(0))
    val visible = start until minOf(start + 5, cards.size)
    val targets = remember { List(4) { FocusRequester() } }
    val browse = targets[0]
    val playFocus = targets[1]
    val lastStop = rememberSaveable(layout) { mutableIntStateOf(0) }
    // On TV keep Up and Down for the filters, actions and grid, even on a long lineup.
    val vertical = layout == CatalogCarouselLayout.Lineup && toGrid == null
    var browsing by remember { mutableStateOf(false) }
    TvRequestedFocus(playFocus, layout, requestFocus)
    fun move(delta: Int): Boolean {
        if (cards.size == 1) return false
        select((index + delta + cards.size) % cards.size)
        return true
    }
    val picker = Modifier.then(if (entry != null) Modifier.focusRequester(entry) else Modifier)
        .focusRequester(browse).onFocusChanged {
        browsing = it.isFocused
        if (it.isFocused) lastStop.intValue = 0
    }.focusProperties { if (above != null) up = above }
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                Key.DirectionLeft -> if (vertical) playFocus.requestPlacedFocus() else move(-1)
                Key.DirectionRight -> move(1)
                Key.DirectionUp -> vertical && (index > 0 || entry == null) && move(-1)
                Key.DirectionDown -> if (vertical && (index < cards.lastIndex || entry == null)) move(1)
                    else playFocus.requestPlacedFocus()
                else -> false
            }
        }.semantics {
            contentDescription = card.title
            stateDescription = "${index + 1} of ${cards.size}"
        }.pointerClickable(interactionSource = null, indication = null, role = Role.Button, onClickLabel = "Details") { details(card) }
    val landing = if (entry == null) Modifier else Modifier.focusProperties {
        onEnter = { targets[lastStop.intValue].requestPlacedFocus() }
    }
    BoxWithConstraints(modifier.fillMaxWidth().then(landing).onFocusChanged { onFocusChanged(it.hasFocus) }.focusGroup()) {
        val inset = if (entry == null) 96 else 0
        val scale = maxWidth / (1728 + inset * 2).dp
        val shown = selectedDetails ?: card
        if (!loadArtwork) {
            val height = when (layout) {
                CatalogCarouselLayout.DoubleFeature -> if (cards.size == 1) 578 else 620
                CatalogCarouselLayout.Lineup -> 684
                CatalogCarouselLayout.Filmstrip -> 608
            }
            Spacer(Modifier.height(height.dp * scale))
            return@BoxWithConstraints
        }
        val actions = @Composable {
            val saving = LocalPendingMutation.current.isPending(saveTarget(card))
            CarouselActions(layout, scale, card, isSaved(card), saving, targets, lastStop, toGrid, { move(-1) },
                { play(card) }, { save(card) }, { details(card) })
        }
        when (layout) {
            CatalogCarouselLayout.DoubleFeature -> DoubleFeature(cards, index, shown, scale, inset, picker, browsing, select, actions)
            CatalogCarouselLayout.Lineup -> Lineup(cards, index, shown, visible, scale, inset, heading, picker, browsing, select, actions)
            CatalogCarouselLayout.Filmstrip -> Filmstrip(cards, index, shown, visible, scale, inset, picker, browsing, select, actions)
        }
    }
}

@Composable
private fun CarouselActions(layout: CatalogCarouselLayout, scale: Float, card: Card, saved: Boolean,
    saving: Boolean, targets: List<FocusRequester>, lastStop: MutableIntState, toGrid: (() -> Unit)?, previous: () -> Boolean,
    play: () -> Unit, save: () -> Unit, details: () -> Unit) {
    val compact = layout == CatalogCarouselLayout.DoubleFeature
    val full = layout == CatalogCarouselLayout.Filmstrip
    val radius = (if (compact) 14 else 40).dp * scale
    val height = 76.dp * scale
    fun button(stop: Int) = Modifier.height(height).focusRequester(targets[stop])
        .onFocusChanged { if (it.isFocused) lastStop.intValue = stop }
        .focusProperties { up = targets[0] }
        .onPreviewKeyEvent {
            if (it.type != KeyEventType.KeyDown || it.key != Key.DirectionDown || toGrid == null) false
            else { toGrid(); true }
        }
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp * scale)) {
        TvAction(button(1).width(208.dp * scale).onPreviewKeyEvent {
            it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft && previous()
        }, scale, primary = true, enabled = !card.isPlayPending(), keepFocus = true, cornerRadius = radius, activate = play) { ink ->
            if (card.isPlayPending()) PendingActionSpinner(Modifier.size(26.dp * scale), size = 26.dp * scale, strokeWidth = 3.dp * scale, color = ink)
            else Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(26.dp * scale), ink)
            Spacer(Modifier.width(12.dp * scale))
            Text("Play", color = ink, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
        }
        TvAction(button(2).width(if (compact) height else 192.dp * scale).saveActionName(saved), scale,
            contentPadding = PaddingValues(0.dp), cornerRadius = radius, activate = save, enabled = !saving, keepFocus = true) { ink ->
            if (saving) MutationSpinner(28.dp, ink, scale = scale)
            else Icon(if (saved) Lucide.Check else Lucide.Plus, null, Modifier.size(30.dp * scale), ink)
            if (!compact) {
                Spacer(Modifier.width(10.dp * scale))
                Text("My List", color = ink, fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold)
            }
        }
        TvAction(button(3).width(if (full) 192.dp * scale else height).focusProperties { right = targets[0] },
            scale, contentPadding = PaddingValues(0.dp), cornerRadius = radius, activate = details) { ink ->
            Icon(Lucide.Info, if (full) null else "Details", Modifier.size(30.dp * scale), ink)
            if (full) {
                Spacer(Modifier.width(10.dp * scale))
                Text("Details", color = ink, fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun CarouselTitle(card: Card, scale: Float, width: Int, height: Int, modifier: Modifier = Modifier) {
    TitleLogo(card.logo, card.title, modifier.size(width.dp * scale, height.dp * scale),
        contentAlignment = Alignment.BottomStart, logoAlignment = Alignment.BottomStart, logoModifier = Modifier.fillMaxSize()) {
        Text(card.title, fontSize = (if (width < 300) 30 * scale else 52 * scale).sp, color = Palette.text,
            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CarouselCopy(card: Card, scale: Float, lines: Int) {
    val ratings = LocalShowRatings.current
    val parts = remember(card, ratings) { card.metadataParts(includeRating = ratings) }
    if (parts.isNotEmpty()) Text(parts.joinToString("  ·  "), color = Palette.text, fontWeight = FontWeight.Medium,
        fontSize = (23 * scale).sp, lineHeight = (30 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    card.description?.takeIf(String::isNotBlank)?.let { story ->
        Text(story, Modifier.padding(top = 14.dp * scale).allowsTruncation("Bounded carousel synopsis"),
            color = Palette.body, fontSize = (25 * scale).sp, lineHeight = (34 * scale).sp,
            maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun BoxScope.FeatureDetails(card: Card, scale: Float, lineup: Boolean, actions: @Composable () -> Unit) {
    Column(Modifier.align(Alignment.BottomStart)
        .padding(start = (if (lineup) 96 else 62).dp * scale, bottom = 54.dp * scale)
        .width((if (lineup) 768 else 596).dp * scale)) {
        CarouselTitle(card, scale, if (lineup) 590 else 550, 128)
        Spacer(Modifier.height(24.dp * scale))
        CarouselCopy(card, scale, if (lineup) 2 else 3)
        Spacer(Modifier.height(24.dp * scale))
        actions()
    }
}

private fun Modifier.selectablePreview(card: Card, select: () -> Unit) = focusProperties { canFocus = false }
    .pointerClickable(interactionSource = null, indication = null, role = Role.Button, onClickLabel = card.title, onClick = select)

private val lowerFade = Brush.verticalGradient(0f to Color.Transparent, .36f to Color.Transparent, 1f to Color(0xE50B0B0C))
private val sideFade = Brush.horizontalGradient(0f to Palette.surface, .2f to Palette.surface, .67f to Color.Transparent)
private val listFade = Brush.horizontalGradient(0f to Palette.background, .26f to Color(0xBB0B0B0C), .68f to Color.Transparent, 1f to Palette.background)
private val edgeFade = Brush.verticalGradient(0f to Palette.background, .18f to Color.Transparent, .35f to Color.Transparent, 1f to Palette.background)

@Composable
private fun DoubleFeature(cards: List<Card>, index: Int, card: Card, scale: Float, inset: Int, picker: Modifier, browsing: Boolean,
    select: (Int) -> Unit, actions: @Composable () -> Unit) {
    val next = (index + 1) % cards.size
    val shape = RoundedCornerShape(28.dp * scale)
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(578.dp * scale).padding(start = inset.dp * scale,
            end = (if (cards.size == 1) inset else minOf(inset, 8)).dp * scale), horizontalArrangement = Arrangement.spacedBy(26.dp * scale)) {
            Box(Modifier.weight(1f).fillMaxHeight().insetFocusOutline(browsing, 28.dp * scale, 4.dp * scale)
                .clip(shape).background(Palette.surface)) {
                Box(Modifier.matchParentSize().then(picker)) {
                    CollectionArt(card, 1152, scale, Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(.79f))
                    Box(Modifier.matchParentSize().background(sideFade).background(lowerFade))
                }
                FeatureDetails(card, scale, false, actions)
            }
            if (cards.size > 1) Box(Modifier.width(302.dp * scale).fillMaxHeight().clip(shape)
                .background(Palette.surface).selectablePreview(cards[next]) { select(next) }) {
                CollectionArt(cards[next], 580, scale, priority = ImagePriority.Visible)
                Box(Modifier.matchParentSize().background(lowerFade))
                Text("UP NEXT", Modifier.padding(32.dp * scale), fontSize = (18 * scale).sp, letterSpacing = (2.5f * scale).sp,
                    color = Palette.text, fontWeight = FontWeight.Bold)
                CarouselTitle(cards[next], scale, 226, 108, Modifier.align(Alignment.BottomCenter).padding(bottom = 60.dp * scale))
            }
        }
        if (cards.size > 1) Row(Modifier.align(Alignment.CenterHorizontally).padding(top = 34.dp * scale),
            horizontalArrangement = Arrangement.spacedBy(10.dp * scale)) {
            val start = (index - 4).coerceIn(0, (cards.size - 9).coerceAtLeast(0))
            for (i in start until minOf(start + 9, cards.size)) {
                Spacer(Modifier.size((if (i == index) 54 else 24).dp * scale, 8.dp * scale)
                    .background(if (i == index) { if (browsing) Palette.accent else Palette.text } else Palette.tertiary.copy(.55f),
                        RoundedCornerShape(50)))
            }
        }
    }
}

@Composable
private fun Lineup(cards: List<Card>, index: Int, shown: Card, visible: IntRange, scale: Float, inset: Int, heading: String,
    picker: Modifier, browsing: Boolean, select: (Int) -> Unit, actions: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().height(684.dp * scale)) {
        Box(Modifier.width((1250 + inset).dp * scale).fillMaxHeight().background(Palette.background)) {
            CollectionArt(shown, 1280, scale)
            Box(Modifier.matchParentSize().background(listFade).background(edgeFade))
            FeatureDetails(shown, scale, true, actions)
        }
        Column(Modifier.align(Alignment.CenterEnd).padding(end = inset.dp * scale).width(478.dp * scale).then(picker),
            verticalArrangement = Arrangement.spacedBy(6.dp * scale)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp * scale), verticalAlignment = Alignment.CenterVertically) {
                Text(heading, Modifier.weight(1f), fontSize = (28 * scale).sp, color = Palette.text,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${(index + 1).number()} / ${cards.size.number()}", fontSize = (19 * scale).sp, color = Palette.secondary)
            }
            for (i in visible) key(i) {
                val card = cards[i]
                val active = i == index
                val focus = browsing && active
                val fill = when { focus -> Palette.text; active -> Palette.raised; else -> Color.Transparent }
                Row(Modifier.fillMaxWidth().height(112.dp * scale).clip(RoundedCornerShape(12.dp * scale))
                    .background(fill).selectablePreview(card) { select(i) },
                    verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(4.dp * scale).fillMaxHeight().background(if (active) Palette.accent else Color.Transparent))
                    CardPicture(card, null, Modifier.padding(start = 8.dp * scale).size(146.dp * scale, 84.dp * scale)
                        .clip(RoundedCornerShape(8.dp * scale)).background(Palette.surface), slotWidth = 240, slotHeight = 135)
                    Column(Modifier.weight(1f).padding(start = 22.dp * scale, end = 10.dp * scale)) {
                        Text(card.title, color = if (focus) Palette.background else Palette.text, fontSize = (23 * scale).sp,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val summary = card.metadata?.let { meta ->
                            listOfNotNull(meta.year?.toString(), meta.genres.take(2).joinToString(" / ").ifBlank { null }).joinToString("  ·  ")
                        }.orEmpty()
                        if (summary.isNotBlank()) Text(summary, Modifier.padding(top = 6.dp * scale),
                            fontSize = (18 * scale).sp, color = if (focus) Palette.surface3 else Palette.secondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private fun Int.number() = toString().padStart(2, '0')

@Composable
private fun Filmstrip(cards: List<Card>, index: Int, shown: Card, visible: IntRange, scale: Float, inset: Int, picker: Modifier,
    browsing: Boolean, select: (Int) -> Unit, actions: @Composable () -> Unit) {
    Column(Modifier.padding(horizontal = inset.dp * scale)) {
        Row(Modifier.fillMaxWidth().height(470.dp * scale).then(picker),
            horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            for (i in visible) key(if (i == index) -1 else i) {
                val active = i == index
                val card = if (active) shown else cards[i]
                val tile = if (active) Modifier.weight(1f) else Modifier.width(145.dp * scale).selectablePreview(card) { select(i) }
                Box(tile.fillMaxHeight().clip(RoundedCornerShape(20.dp * scale)).background(Palette.surface)) {
                    if (active) {
                        CollectionArt(card, 1080, scale)
                        Box(Modifier.matchParentSize().background(lowerFade))
                        CarouselTitle(card, scale, 580, 120, Modifier.align(Alignment.BottomStart)
                            .padding(start = 44.dp * scale, bottom = 42.dp * scale))
                        if (browsing) Spacer(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(6.dp * scale).background(Palette.accent))
                    } else {
                        CardPicture(card, card.title, frame = PictureFrame.PosterThumbnail, slotWidth = 240, slotHeight = 360) {
                            Text(card.title, Modifier.align(Alignment.Center).padding(10.dp * scale), fontSize = (22 * scale).sp,
                                maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.matchParentSize().background(lowerFade))
                        Text((i + 1).number(), Modifier.align(Alignment.BottomCenter).padding(bottom = 22.dp * scale),
                            fontSize = (39 * scale).sp, fontWeight = FontWeight.Bold, color = Palette.text)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 26.dp * scale).heightIn(min = 112.dp * scale), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 40.dp * scale)) { CarouselCopy(shown, scale, 2) }
            actions()
        }
    }
}

@Composable
private fun CollectionArt(card: Card, width: Int, scale: Float, modifier: Modifier = Modifier.fillMaxSize(),
    priority: ImagePriority = ImagePriority.Hero) {
    val choice = rememberPictureChoice(card, PictureFrame.Backdrop)
    val art = choice.art ?: return
    val pixels = with(LocalDensity.current) { (width.dp * scale).roundToPx().coerceIn(1, width) }
    val model = remember(art, pixels) { sizedArtwork(art.url, pixels, pixels * 9 / 16) }
    key(choice.attempt) {
        BufferedArtwork(model, modifier, priority = priority, onReady = { choice.ready() },
            onError = { _, failure -> choice.fail(art.url, failure) })
    }
}
