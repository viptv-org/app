package org.viptv.app.features.details

import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette
import org.viptv.app.connection.DetailFocus
import org.viptv.engine.wire.AddonFailure
import org.viptv.app.connection.epochMillis
import org.viptv.app.state.DetailSourcePreview
import org.viptv.app.state.TitleContinuation
import org.viptv.app.state.resolveSeriesEpisodesContinuation
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.app.components.Button
import org.viptv.app.components.BackControl
import org.viptv.app.components.AddonFailureNotice
import org.viptv.app.components.PageMessage
import org.viptv.app.components.PinnedHeaderSurface
import org.viptv.app.components.LandOnItem
import org.viptv.app.components.listItemEntrance
import org.viptv.app.components.rememberListEntrance
import org.viptv.app.connection.seasonNumber
import org.viptv.app.connection.episodeUpcoming
import org.viptv.app.connection.lastReleasedOrder

@Composable
fun DetailsScreen(detail: DetailSnapshot?, busy: Boolean, error: String?, back: () -> Unit, sources: (Card) -> Unit, television: Boolean = false, tablet: Boolean = false, browser: Boolean = false, save: (Card) -> Unit = {}, saved: Boolean = false, open: (Card) -> Unit = sources, loadPage: (Long) -> Unit = {}, playFromStart: ((Card) -> Unit)? = null,
    chooseSource: (Card) -> Unit = sources,
    continuing: List<Card> = emptyList(),
    paging: Boolean = true,
    playTap: Boolean = false,
    retry: (() -> Unit)? = null,
    pageError: String? = null,
    retryPage: (() -> Unit)? = null,
    closeFocusOnOpen: Boolean = true,
    focus: DetailFocus? = null,
    sourcePreview: DetailSourcePreview? = null,
    previewSources: ((Card) -> Unit)? = null,
    cancelSourcesPreview: (() -> Unit)? = null,
    manageAddons: () -> Unit = {},
    failures: List<AddonFailure> = emptyList(),
    browserPage: @Composable (@Composable () -> Unit) -> Unit = { page -> page() }) {
    DetailSourcePreviewEffect(detail, continuing, previewSources, cancelSourcesPreview,
        episodesLoading = busy && detail?.episodes.isNullOrEmpty())
    if (television) {
        TvDetailsScreen(detail, busy, error, sources, chooseSource = chooseSource, extras = remember(detail, continuing) { detailExtras(detail, continuing) }, open = open, save = save, saved = saved, loadPage = loadPage, playFromStart = playFromStart, back = back,
            continuing = continuing, shown = paging, playTap = playTap, retry = retry, pageError = pageError, retryPage = retryPage, focus = focus, sourcePreview = sourcePreview, failures = failures)
        return
    }
    if (detail == null && busy && !browser) { DetailLoadingLayout(false); return }
    if (detail == null && !busy) {
        DetailUnavailable(error, back, retry)
        return
    }
    if (tablet) { TabletDetailsScreen(detail, busy, error, back, sources, save = save, saved = saved, open = open, loadPage = loadPage, continuing = continuing, paging = paging, focus = focus, retry = retry, pageError = pageError, retryPage = retryPage, manageAddons = manageAddons, failures = failures, playFromStart = playFromStart, chooseSource = chooseSource, sourcePreview = sourcePreview); return }
    if (browser) { BrowserDetailsDialog(detail, busy, error, back, sources, save = save, saved = saved, open = open, loadPage = loadPage, continuing = continuing, paging = paging, closeFocusOnOpen = closeFocusOnOpen, focus = focus, retry = retry, pageError = pageError, retryPage = retryPage, manageAddons = manageAddons, failures = failures, playFromStart = playFromStart, chooseSource = chooseSource, sourcePreview = sourcePreview, page = browserPage); return }
    val seasons = remember(detail?.episodes, detail?.seasons) { detailSeasons(detail?.episodes.orEmpty(), detail?.seasons.orEmpty()) }
    val airDateNow = remember { epochMillis() }
    val latestReleased = remember(detail?.episodes) { lastReleasedOrder(detail?.episodes.orEmpty(), airDateNow) }
    val resume = remember(detail, continuing, airDateNow) { detailResume(detail, continuing, airDateNow) }
    val heroItem = remember(detail, continuing) { detail?.let { detailItem(it, continuing) } }
    val heroEpisode = remember(resume, detail) { detail?.let(resume::heroEpisode) }
    val seasonChoice = rememberSeasonChoice(detail, focus)
    val seasonPicked = LocalDetailSeasonPicked.current
    val facts = remember(detail) { detail?.detailFacts().orEmpty() }
    val hasRelated = detail?.recommendations?.isNotEmpty() == true
    val sectionState = rememberDetailSection(detail?.item, detail?.episodes?.isNotEmpty() == true, hasRelated, facts.isNotEmpty())
    val landedRelated = rememberSaveable(detail?.item?.provider_id, detail?.item?.identity) { mutableStateOf(false) }
    val landingRelated = focus?.related == true && hasRelated && !landedRelated.value
    val section = if (landingRelated) DetailSection.Related else sectionState.value
    SideEffect {
        if (landingRelated) {
            landedRelated.value = true
            sectionState.value = DetailSection.Related
        }
    }
    val selected = seasonChoice.selected(seasons, resume)
    val entrance = rememberListEntrance(detail?.episodes?.isNotEmpty() == true)
    AutomaticEpisodes(selected, detail?.next_cursor, busy, loadPage, enabled = paging && section == DetailSection.Episodes,
        scopeKey = detail?.item?.let { it.provider_id to it.identity })
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val phone = maxWidth < 640.dp
        val gutter = if (phone) 16.dp else 40.dp
        val listState = rememberDetailListState(detail?.item)
        val desktop = !phone && !tablet
        val episodesShown = detail != null && (!desktop && section == DetailSection.Episodes || desktop && seasons.isNotEmpty())
        val landing = if (!episodesShown || focus?.related == true) null
            else (if (playTap || focus != null) resume.indexIn(selected?.episodes) else null) ?: focus.episodeIn(selected)
        val resumeIndex = landing?.let { episode ->
            (if (busy) 1 else 0) + (if (error != null) 1 else 0) + 1 +
                (if (failures.isNotEmpty() && !busy && error == null) 1 else 0) +
                (if (desktop) 0 else 1) + 1 + episode }
        LandOnResume(seasonChoice, listState, resumeIndex, selected, clearance = if (phone) 56.dp else 0.dp)
        val relatedIndex = if (desktop && focus?.related == true && hasRelated && !busy && error == null) {
            1 + (if (failures.isNotEmpty()) 1 else 0) + (if (seasons.isNotEmpty()) 1 + (selected?.episodes?.size ?: 0) else 0)
        } else null
        LandOnItem(listState, relatedIndex)
        val reveal = rememberContentReveal(!busy)
        val hasHeroArt = detail?.item?.let { !it.landscape.isNullOrBlank() || !it.poster.isNullOrBlank() } == true || busy
        val scrollThreshold = if (hasHeroArt) 240 else 16
        val scrolled by remember(phone, listState, scrollThreshold) { derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > scrollThreshold } }
        LazyColumn(Modifier.fillMaxSize(), state = listState,
            contentPadding = PaddingValues(top = if (phone) 0.dp else 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(if (phone) 18.dp else 24.dp),
            topEdgeFade = false) {
            if (busy && !phone) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = gutter), color = Palette.accent) }
            detail?.let { value ->
                item(key = "hero") {
                    val item = heroItem ?: value.item
                    if (phone) PhoneDetailHero(item, sources, save, saved, heroEpisode, sourcePreview = sourcePreview, chooseSource = chooseSource,
                        playFromStart = playFromStart, downloadEpisodes = value.episodes, downloadSeason = selected?.number, busy = busy)
                    else Box(Modifier.padding(bottom = 20.dp)) {
                        DesktopDetailHero(item, sources, save, saved, playFromStart, chooseSource = chooseSource,
                            sourcePreview = sourcePreview, resumeEpisode = heroEpisode, downloadEpisodes = value.episodes, downloadSeason = selected?.number)
                    }
                }
                if (failures.isNotEmpty() && !busy && error == null) item(key = "addon-failure") {
                    AddonFailureNotice(failures, manageAddons, Modifier.padding(horizontal = gutter, vertical = 4.dp))
                }
                when {
                    !busy && error != null -> item(key = "failure") {
                        DetailInlineFailure(error, retry, Modifier.padding(horizontal = gutter, vertical = if (phone) 64.dp else 0.dp))
                    }
                    busy -> item(key = "skeleton") {
                        Box(Modifier.padding(horizontal = gutter)) { DetailBelowSkeleton(phone, desktop) }
                    }
                    else -> {
                        if (!desktop && detailSections(seasons.isNotEmpty(), value.recommendations.isNotEmpty(), facts.isNotEmpty()).isNotEmpty()) item(key = "sections") {
                            DetailSections(section, seasons.isNotEmpty(), value.recommendations.isNotEmpty(), facts.isNotEmpty(),
                                { sectionState.value = it }, Modifier.padding(horizontal = gutter).graphicsLayer { alpha = reveal.value })
                        }
                        if (!desktop && section == DetailSection.Information && facts.isNotEmpty()) item(key = "information") {
                            DetailFacts(facts, Modifier.padding(horizontal = gutter).graphicsLayer { alpha = reveal.value })
                        }
                        if ((!desktop && section == DetailSection.Episodes || desktop && seasons.isNotEmpty())) selected?.let { season ->
                            item {
                                Box(Modifier.padding(if (desktop) PaddingValues(start = 40.dp, end = 40.dp) else PaddingValues(horizontal = gutter)).graphicsLayer { alpha = reveal.value }) {
                                    DetailSeasonPicker(seasons, season, phone) { number ->
                                        seasonChoice.pick(number)
                                        detail?.item?.let { title -> seasonPicked(title, number) }
                                        seasons.find { it.number == number }?.nextOffset?.let(loadPage)
                                    }
                                }
                            }
                            val openEpisode: (Card) -> Unit = { episode ->
                                if (episode.direct_play || value.item.direct_play) sources(episode.copy(direct_play = true))
                                else chooseSource(episode)
                            }
                            if (phone) itemsIndexed(season.episodes, key = { _, episode -> episodeKey(episode) }) { index, episode ->
                                DetailEpisodeCard(resume.shown(episode), true, { openEpisode(episode) }, Modifier.fillMaxWidth().padding(horizontal = gutter).listItemEntrance(index, entrance.animate).graphicsLayer { alpha = reveal.value }, comingUp = episodeUpcoming(episode, latestReleased, airDateNow), download = true)
                            } else itemsIndexed(season.episodes, key = { _, episode -> episodeKey(episode) }) { index, episode ->
                                DesktopEpisodeRow(resume.shown(episode), { openEpisode(episode) }, modifier = Modifier.padding(if (desktop) PaddingValues(start = 40.dp, end = 40.dp) else PaddingValues(horizontal = gutter)).listItemEntrance(index, entrance.animate).graphicsLayer { alpha = reveal.value }, comingUp = episodeUpcoming(episode, latestReleased, airDateNow), download = true)
                            }
                        }
                        if (value.recommendations.isNotEmpty() && (!desktop && section == DetailSection.Related || desktop)) item(key = "related") {
                            Column(Modifier.padding(bottom = if (desktop) 24.dp else 0.dp).graphicsLayer { alpha = reveal.value },
                                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                                if (desktop) Text(RELATED_HEADING, Modifier.padding(horizontal = gutter), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                RelatedTitles(value.recommendations, open, Modifier.fillMaxWidth(), showHeading = !desktop, gutter = gutter)
                            }
                        }
                    }
                }
                if (!busy && pageError != null) item(key = "page-failure") {
                    DetailInlineFailure(pageError, retryPage, Modifier.padding(horizontal = gutter, vertical = if (phone) 12.dp else 0.dp))
                }
            }
        }
        if (busy && phone) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.accent)
        }
        if (phone) PinnedHeaderSurface(scrolled, Modifier.align(Alignment.TopStart).fillMaxWidth()) {
            BackControl(back, Modifier.align(Alignment.CenterStart).offset(x = 16.dp), glass = true)
            org.viptv.app.cast.CastButton(org.viptv.app.cast.CastButtonStyle.Header, Modifier.align(Alignment.CenterEnd).offset(x = (-16).dp))
            if (scrolled) detail?.item?.title?.let { Text(it, Modifier.align(Alignment.Center).widthIn(max = 220.dp),
                fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}


internal fun seriesResumeEpisode(detail: DetailSnapshot, nowMillis: Long = epochMillis()): Card? {
    if (detail.item.identity.kind != "series") return null
    return when (val continuation = resolveSeriesEpisodesContinuation(detail.episodes, nowMillis)) {
        is TitleContinuation.Resume -> continuation.card
        is TitleContinuation.NextEpisode -> continuation.card
        TitleContinuation.Play, TitleContinuation.Finished -> null
    }
}

internal fun remainingMinutesLabel(card: Card): String? {
    val progress = card.progress ?: 0.0
    val runtime = card.metadata?.runtime_minutes ?: return null
    val remaining = kotlin.math.round((1.0 - progress) * runtime).toLong()
    return if (remaining > 0) "${remaining}m left" else "Almost done"
}

internal fun detailExtras(detail: DetailSnapshot?, continuing: List<Card>, nowMillis: Long = epochMillis()): TvDetailExtras {
    if (detail == null) return TvDetailExtras()
    val item = detailItem(detail, continuing)
    val resume = detailResume(detail, continuing, nowMillis).heroEpisode(detail) ?: item.takeIf(::resuming)
    return TvDetailExtras(resume = resume, resumeLabel = resume?.let(::heroPlayLabel),
        remaining = resume?.takeIf(::resuming)?.let(::remainingMinutesLabel), recommendations = detail.recommendations)
}


@Composable
private fun DetailUnavailable(error: String?, back: () -> Unit, retry: (() -> Unit)?) {
    PageMessage(restsIn = PaddingValues(0.dp)) { Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        Text("This title couldn’t load", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        Text(error ?: "The provider didn’t return this title’s details.", color = Palette.secondary)
        Spacer(Modifier.height(20.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, androidx.compose.ui.Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            retry?.let { again -> Button(onClick = again) { Text("Try again") } }
            Button(onClick = back) { Text("Go back") }
        }
    } }
}

@Composable
private fun DetailSourcePreviewEffect(detail: DetailSnapshot?, continuing: List<Card>, previewSources: ((Card) -> Unit)?,
    cancelSourcesPreview: (() -> Unit)?, episodesLoading: Boolean) {
    val previewCard = remember(detail, continuing) { detail?.let { shownCard(it, continuing) } } ?: return
    if (detail?.item?.direct_play == true || previewCard.direct_play) {
        DisposableEffect(previewCard.identity, previewCard.provider_id) {
            cancelSourcesPreview?.invoke()
            onDispose {}
        }
        return
    }
    DisposableEffect(previewCard.identity, previewCard.provider_id, detail?.episodes?.isNotEmpty(), episodesLoading) {
        previewSources?.invoke(previewCard)
        onDispose {}
    }
    DisposableEffect(Unit) {
        onDispose { cancelSourcesPreview?.invoke() }
    }
}
