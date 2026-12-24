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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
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
import org.viptv.app.connection.episodeUpcoming
import org.viptv.app.connection.lastReleasedOrder

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TabletDetailsScreen(detail: DetailSnapshot?, busy: Boolean, error: String?, back: () -> Unit, play: (Card) -> Unit, save: (Card) -> Unit = {}, saved: Boolean = false, open: (Card) -> Unit = play, loadPage: (Long) -> Unit = {},
    continuing: List<Card> = emptyList(), paging: Boolean = true, focus: DetailFocus? = null, retry: (() -> Unit)? = null, pageError: String? = null, retryPage: (() -> Unit)? = null,
    manageAddons: () -> Unit = {}, failures: List<AddonFailure> = emptyList(), playFromStart: ((Card) -> Unit)? = null, chooseSource: (Card) -> Unit = play,
    sourcePreview: DetailSourcePreview? = null) {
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
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxHeight().then(if (selected == null) Modifier.fillMaxWidth()
                else Modifier.width(if (paneWidth >= 1100.dp) 560.dp else paneWidth * .5f))) {
                heroItem?.let { card ->
                    val landscape = card.landscape?.takeIf { it.isNotBlank() }
                    val poster = card.poster?.takeIf { it.isNotBlank() }
                    val posterOnly = landscape == null && poster != null
                    val hasArtwork = landscape != null || poster != null
                    when {
                        landscape != null -> {
                            AsyncImage(landscape, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            Box(Modifier.fillMaxSize().background(Scrim.tabletDetailPane))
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
                    val alignTop = !hasArtwork && !busy
                    LazyColumn(Modifier.fillMaxSize(), state = heroList,
                        verticalArrangement = Arrangement.spacedBy(24.dp, if (alignTop) Alignment.Top else Alignment.Bottom),
                        contentPadding = PaddingValues(top = if (alignTop) 96.dp else 72.dp, bottom = 36.dp)) {
                        item {
                            Column(Modifier.padding(horizontal = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (posterOnly) {
                                    Box(Modifier.width(152.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp))
                                        .background(Palette.surface)) {
                                        BufferedArtwork(poster, Modifier.fillMaxSize())
                                    }
                                }
                                TitleLogo(card.logo, card.title, logoModifier = Modifier.width(300.dp).height(92.dp)) {
                                    Text(card.title, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
                                }
                                if (card.hasMediaMetadata(kindFirst = true)) MediaMetadata(card, kindFirst = true)
                                card.description?.ifBlank { null }?.let { Text(it, fontSize = 15.sp, lineHeight = 22.sp, color = Palette.body) }
                                HeroStarring(card, 14.sp, 20.sp)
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
                        if (!busy && error != null) item(key = "failure") {
                            DetailInlineFailure(error, retry, Modifier.padding(horizontal = 32.dp))
                        }
                        if (failures.isNotEmpty() && !busy && error == null) item(key = "addon-failure") {
                            AddonFailureNotice(failures, manageAddons, Modifier.padding(horizontal = 32.dp))
                        }
                        if (detail!!.recommendations.isNotEmpty()) item(key = "related") { RelatedTitles(detail.recommendations, open, gutter = 32.dp) }
                    }
                }
                BackControl(back, Modifier.offset(x = 24.dp, y = 36.dp), glass = true)
                org.viptv.app.cast.CastButton(org.viptv.app.cast.CastButtonStyle.Header, Modifier.align(Alignment.TopEnd).offset(x = (-24).dp, y = 36.dp))
                if (busy) LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth(), color = Palette.accent)
            }
            selected?.let { season ->
                LazyColumn(Modifier.weight(1f).fillMaxHeight(), state = episodesList, contentPadding = PaddingValues(horizontal = 28.dp, vertical = 40.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    item { DetailSeasonPicker(seasons, season, false) {
                        seasonChoice.pick(it)
                        detail?.item?.let { title -> seasonPicked(title, it) }
                        seasons.find { group -> group.number == it }?.nextOffset?.let(loadPage)
                    } }
                    items(season.episodes, key = ::episodeKey) { episode ->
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
            if (selected == null && busy) {
                Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 28.dp, vertical = 40.dp)) {
                    DetailBelowSkeleton(phone = false, desktop = false)
                }
            }
        }
    }
}
