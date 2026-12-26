package org.viptv.app.features.details

import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.ChevronLeft
import com.composables.icons.lucide.Lucide
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.MediaMetadata
import org.viptv.app.components.TitleLogo
import org.viptv.app.components.hasMediaMetadata
import org.viptv.app.features.home.BufferedArtwork
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.state.DetailSourcePreview
import org.viptv.app.theme.Palette
import org.viptv.app.theme.Scrim
import org.viptv.app.connection.DetailFocus
import org.viptv.engine.wire.AddonFailure
import org.viptv.app.connection.epochMillis
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.app.components.Button
import org.viptv.app.components.AddonFailureNotice
import org.viptv.app.components.BackControl
import org.viptv.app.components.IconButton
import org.viptv.app.components.LandOnItem
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.connection.episodeUpcoming
import org.viptv.app.connection.lastReleasedOrder
import org.viptv.app.components.PageMessage
import androidx.compose.ui.text.style.TextAlign

private val HeroTop = 96.dp
private val HeroBottom = 36.dp
private val HeroGap = 24.dp
private val HeroRoom = 580.dp
private val RoomBelowWideHero = 120.dp..330.dp
private val RoomBelowPaneHero = 64.dp..330.dp
private val HeroLogoHeight = 92.dp
private val HeroPosterHeight = 96.dp..228.dp
private val HeroSpacing = 12.dp
private val TextShade = 300.dp
private const val WideTextLines = 3
private const val PaneTextLines = 5
private const val NarrowPaneTextLines = 7

private fun heroHeight(page: Dp, twoPanes: Boolean): Dp = (page - HeroTop - HeroBottom - HeroGap).let { room ->
    room - (room - HeroRoom).coerceIn(if (twoPanes) RoomBelowPaneHero else RoomBelowWideHero)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TabletDetailsScreen(detail: DetailSnapshot?, busy: Boolean, error: String?, back: () -> Unit, play: (Card) -> Unit, save: (Card) -> Unit = {}, saved: Boolean = false, open: (Card) -> Unit = play, loadPage: (Long) -> Unit = {},
    continuing: List<Card> = emptyList(), paging: Boolean = true, focus: DetailFocus? = null, retry: (() -> Unit)? = null, pageError: String? = null, retryPage: (() -> Unit)? = null,
    manageAddons: () -> Unit = {}, failures: List<AddonFailure> = emptyList(), playFromStart: ((Card) -> Unit)? = null, chooseSource: (Card) -> Unit = play,
    sourcePreview: DetailSourcePreview? = null, loaded: Boolean = true) {
    val seasons = remember(detail?.episodes, detail?.seasons) { detailSeasons(detail?.episodes.orEmpty(), detail?.seasons.orEmpty()) }
    val airDateNow = remember { epochMillis() }
    val latestReleased = remember(detail?.episodes) { lastReleasedOrder(detail?.episodes.orEmpty(), airDateNow) }
    val resume = remember(detail, continuing, airDateNow) { detailResume(detail, continuing, airDateNow) }
    val heroItem = remember(detail, continuing) { detail?.let { detailItem(it, continuing) } }
    val heroEpisode = remember(resume, detail) { detail?.let(resume::heroEpisode) }
    val seasonChoice = rememberSeasonChoice(detail, focus)
    val seasonPicked = LocalDetailSeasonPicked.current
    val selected = seasonChoice.selected(seasons, resume)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth < 800.dp) {
            DetailsScreen(detail, busy, error, back, play, save = save, saved = saved, open = open, loadPage = loadPage,
                continuing = continuing, paging = paging, focus = focus, retry = retry, pageError = pageError, retryPage = retryPage,
                playFromStart = playFromStart, chooseSource = chooseSource, sourcePreview = sourcePreview,
                manageAddons = manageAddons, failures = failures)
            return@BoxWithConstraints
        }
        AutomaticEpisodes(selected, detail?.next_cursor, busy, loadPage, enabled = paging, scopeKey = detail?.item?.let { it.provider_id to it.identity })
        val episodesList = rememberDetailListState(detail?.item)
        val landing = (if (focus != null) resume.indexIn(selected?.episodes) else null) ?: focus.episodeIn(selected)
        LandOnResume(seasonChoice, episodesList, landing?.plus(1), selected)
        val paneWidth = maxWidth
        val twoPanes = selected != null || detail?.item?.identity?.kind == "series"
        val heroHeight = heroHeight(maxHeight - LocalBottomClearance.current, twoPanes)
        val textLines = if (!twoPanes) WideTextLines else if (paneWidth < 900.dp) NarrowPaneTextLines else PaneTextLines
        val failure = error.takeIf { !busy }
        val withoutEpisodes = twoPanes && selected == null && !busy
        var paneTop by remember { mutableFloatStateOf(0f) }
        var titleTop by remember { mutableFloatStateOf(0f) }
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxHeight().then(if (!twoPanes) Modifier.fillMaxWidth()
                else Modifier.width(if (paneWidth >= 1100.dp) 560.dp else paneWidth * .5f))) {
                heroItem?.let { card ->
                    val landscape = card.landscape?.takeIf { it.isNotBlank() }
                    val poster = card.poster?.takeIf { it.isNotBlank() }
                    val posterOnly = landscape == null && poster != null
                    val hasArtwork = landscape != null || poster != null
                    when {
                        landscape != null -> {
                            AsyncImage(landscape, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            Box(Modifier.fillMaxSize().onGloballyPositioned { paneTop = it.positionInRoot().y }.background(Scrim.tabletDetailPane)
                                .drawBehind { drawRect(Scrim.tabletDetailText(titleTop - paneTop, TextShade.toPx())) })
                        }
                        posterOnly -> {
                            AsyncImage(poster, null, Modifier.fillMaxSize().blur(48.dp), contentScale = ContentScale.Crop)
                            Box(Modifier.fillMaxSize().background(Scrim.tabletPosterDetail))
                        }
                    }
                    val heroList = rememberDetailListState(card)
                    val relatedIndex = if (focus?.related == true && detail?.recommendations?.isNotEmpty() == true) {
                        1 + (if (failures.isNotEmpty() && !busy) 1 else 0)
                    } else null
                    LandOnItem(heroList, relatedIndex)
                    LazyColumn(Modifier.fillMaxSize(), state = heroList, verticalArrangement = Arrangement.spacedBy(HeroGap),
                        contentPadding = PaddingValues(top = HeroTop, bottom = HeroBottom)) {
                        item {
                            HeroAtBottom(if (hasArtwork) heroHeight else 0.dp, Modifier.padding(horizontal = 32.dp), poster = {
                                if (posterOnly) Box(Modifier.aspectRatio(2f / 3f, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(12.dp))
                                    .background(Palette.surface)) {
                                    BufferedArtwork(poster, Modifier.fillMaxSize())
                                }
                            }, title = {
                                TitleLogo(card.logo, card.title, Modifier.onGloballyPositioned { titleTop = it.positionInRoot().y },
                                    contentAlignment = Alignment.BottomStart, logoModifier = Modifier.width(300.dp).height(HeroLogoHeight)) {
                                    Text(card.title, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
                                }
                            }) {
                                if (card.hasMediaMetadata(kindFirst = true)) MediaMetadata(card, kindFirst = true)
                                val description = card.description?.ifBlank { null }
                                val textRoom = if (hasArtwork && (busy || failure != null || description != null)) heroTextRoom(textLines) else 0.dp
                                if (textRoom > 0.dp || card.heroStarring() != null) Column(Modifier.heightIn(min = textRoom), verticalArrangement = Arrangement.spacedBy(HeroSpacing)) {
                                    if (description != null) Text(description, fontSize = 15.sp, lineHeight = 22.sp, color = Palette.body)
                                    else if (hasArtwork && busy) DetailTextSkeleton(textLines)
                                    HeroStarring(card, 14.sp, 20.sp)
                                }
                                val actions = rememberDetailHeroActionModel(
                                    card = card,
                                    resumeEpisode = heroEpisode,
                                    saved = saved,
                                    canRestart = playFromStart != null,
                                    sourcePreview = sourcePreview,
                                )
                                DetailHeroPlayButton(
                                    actions = actions,
                                    onClick = { play(actions.playTarget) },
                                    modifier = Modifier.fillMaxWidth(),
                                    buttonModifier = Modifier.fillMaxWidth(),
                                    minHeight = 50.dp,
                                    horizontalPadding = 19.dp,
                                    barHorizontalInset = 16.dp,
                                    barBottomPadding = 5.dp,
                                    iconSize = 16.dp,
                                    labelSize = 16.sp,
                                    remainingSize = 14.sp,
                                    fillWidth = true,
                                    centeredWithoutRemaining = true,
                                )
                                HeroRestart(actions, playFromStart, fontSize = 15.sp)
                                if (!actions.directPlay) DetailSourceSummaryPill(actions.sourcePreview) { chooseSource(actions.playTarget) }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    FavoriteAction(card, saved, save)
                                    org.viptv.app.features.downloads.TitleDownloadAction(card, detail!!.episodes, selected?.number,
                                        org.viptv.app.features.downloads.TitleDownloadStyle.Tablet)
                                }
                            }
                        }
                        if (failure != null && !withoutEpisodes) item(key = "failure") {
                            DetailInlineFailure(failure, retry, Modifier.padding(horizontal = 32.dp))
                        }
                        if (failures.isNotEmpty() && !busy && error == null) item(key = "addon-failure") {
                            AddonFailureNotice(failures, manageAddons, Modifier.padding(horizontal = 32.dp))
                        }
                        if (detail!!.recommendations.isNotEmpty()) item(key = "related") { RelatedTitles(detail.recommendations, open, gutter = 32.dp) }
                        else if (busy && selected == null) item(key = "skeleton") { RelatedSkeleton(Modifier.padding(horizontal = 32.dp)) }
                    }
                }
                BackControl(back, Modifier.offset(x = 24.dp, y = 36.dp), glass = true)
                org.viptv.app.cast.CastButton(org.viptv.app.cast.CastButtonStyle.Header, Modifier.align(Alignment.TopEnd).offset(x = (-24).dp, y = 36.dp))
                if (busy) LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth(), color = Palette.accent)
            }
            if (withoutEpisodes) PageMessage(Modifier.weight(1f).fillMaxHeight(), restsIn = PaddingValues(0.dp)) {
                Box(Modifier.padding(horizontal = 28.dp, vertical = 40.dp)) {
                    if (failure != null) DetailInlineFailure(failure, retry, centered = true)
                    else if (loaded) Text(NoEpisodesFound, fontSize = 15.sp, color = Palette.secondary, textAlign = TextAlign.Center)
                }
            } else if (twoPanes) LazyColumn(Modifier.weight(1f).fillMaxHeight(), state = episodesList, contentPadding = PaddingValues(horizontal = 28.dp, vertical = 40.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp), userScrollEnabled = selected != null) {
                if (selected == null) {
                    item { SeasonPickerSkeleton() }
                    items(8) { EpisodeCardSkeleton() }
                    return@LazyColumn
                }
                item { DetailSeasonPicker(seasons, selected, false) {
                    seasonChoice.pick(it)
                    detail?.item?.let { title -> seasonPicked(title, it) }
                    seasons.find { group -> group.number == it }?.nextOffset?.let(loadPage)
                } }
                items(selected.episodes, key = ::episodeKey) { episode ->
                    val openEpisode = {
                        if (episode.direct_play || detail?.item?.direct_play == true) play(episode.copy(direct_play = true))
                        else chooseSource(episode)
                    }
                    DetailEpisodeCard(resume.shown(episode), true, { openEpisode() }, Modifier.fillMaxWidth(), tablet = true, comingUp = episodeUpcoming(episode, latestReleased, airDateNow), download = true)
                }
                if (pageError != null) item(key = "page-failure") {
                    DetailInlineFailure(pageError, retryPage, Modifier.padding(top = 16.dp))
                }
            }
        }
    }
}

@Composable
private fun heroTextRoom(lines: Int): Dp = with(LocalDensity.current) { (22.sp * lines).toDp() + HeroSpacing + 20.sp.toDp() }

@Composable
private fun HeroAtBottom(height: Dp, modifier: Modifier, poster: @Composable () -> Unit, title: @Composable () -> Unit, content: @Composable () -> Unit) {
    Layout(listOf(poster, title, { Column(verticalArrangement = Arrangement.spacedBy(HeroSpacing)) { content() } }), modifier) { (posters, titles, contents), constraints ->
        val loose = constraints.copy(minHeight = 0)
        val below = contents.single().measure(loose)
        val name = titles.single().measure(loose.copy(minWidth = 0))
        val gap = HeroSpacing.roundToPx()
        val nameRoom = if (height > 0.dp) maxOf(name.height, HeroLogoHeight.roundToPx()) else name.height
        val total = maxOf(height.roundToPx(), nameRoom + gap + below.height)
        val nameTop = total - below.height - gap - name.height
        val posterRoom = (nameTop - gap).coerceAtMost(HeroPosterHeight.endInclusive.roundToPx())
        val art = posters.firstOrNull()?.takeIf { posterRoom >= HeroPosterHeight.start.roundToPx() }?.measure(Constraints(maxHeight = posterRoom))
        layout(below.width, total) {
            below.placeRelative(0, total - below.height)
            name.placeRelative(0, nameTop)
            art?.placeRelative(0, nameTop - gap - art.height)
        }
    }
}
