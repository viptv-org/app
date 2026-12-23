package org.viptv.app.features.details

import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.launch
import org.viptv.app.theme.Palette
import org.viptv.app.connection.DetailFocus
import org.viptv.engine.wire.AddonFailure
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.app.components.AddonFailureNotice
import org.viptv.app.components.TextButton
import org.viptv.app.components.requestPlacedFocus
import org.viptv.app.components.LandOnItem
import org.viptv.app.features.settings.TvNoticeDialog
import org.viptv.app.state.DetailSourcePreview

internal enum class TvDetailRow { Hero, Episodes, Recommendations }

private class TvDetailEntry(val first: Boolean) {
    var placed = first
}

internal data class TvDetailExtras(
    val resume: Card? = null,
    val resumeLabel: String? = null,
    val remaining: String? = null,
    val recommendations: List<Card> = emptyList(),
)

@Composable
internal fun TvDetailsScreen(detail: DetailSnapshot?, busy: Boolean, error: String?, sources: (Card) -> Unit,
    extras: TvDetailExtras = TvDetailExtras(), chooseSource: (Card) -> Unit = sources,
    open: (Card) -> Unit = sources, requestInitialFocus: Boolean = true, save: (Card) -> Unit = {}, saved: Boolean = false, loadPage: (Long) -> Unit = {}, playFromStart: ((Card) -> Unit)? = null,
    back: (() -> Unit)? = null, continuing: List<Card> = emptyList(),
    shown: Boolean = true,
    playTap: Boolean = false,
    retry: (() -> Unit)? = null,
    pageError: String? = null,
    retryPage: (() -> Unit)? = null,
    focus: DetailFocus? = null,
    sourcePreview: DetailSourcePreview? = null,
    failures: List<AddonFailure> = emptyList()) {
    if (detail == null && busy) { DetailLoadingLayout(true); return }
    if (detail == null) {
        TvDetailUnavailable(error, scale = 1f, back = back, retry = retry)
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        val card = detail?.item
        val resume = remember(detail, continuing) { detailResume(detail, continuing) }
        val scroll = rememberDetailListState(card)
        val scope = rememberCoroutineScope()
        val playFocus = remember { FocusRequester() }
        val relatedFocus = remember { FocusRequester() }
        val shelfFocus = remember(card?.identity) { ShelfFocusHandle() }
        var notice by remember { mutableStateOf<String?>(null) }
        var seen by rememberSaveable(card?.provider_id, card?.identity) { mutableStateOf(false) }
        var activeRow by rememberSaveable(card?.provider_id, card?.identity) { mutableStateOf(TvDetailRow.Hero) }
        val entry = remember(card?.identity) { TvDetailEntry(first = shown && !playTap && !seen) }
        var episodeMode by remember(card?.identity) { mutableStateOf(activeRow == TvDetailRow.Episodes) }
        val sectionScroll = org.viptv.app.components.rememberTvSectionScroll(scroll)
        val density = LocalDensity.current
        var heroHeight by rememberSaveable(card?.provider_id, card?.identity, scale, density.density, density.fontScale) { mutableIntStateOf(0) }
        var episodesHeight by rememberSaveable(card?.provider_id, card?.identity, scale, density.density, density.fontScale) { mutableIntStateOf(0) }
        fun offset(index: Int): Float = when (index) {
            0 -> 0f
            1 -> heroHeight.toFloat()
            else -> (heroHeight + episodesHeight).toFloat()
        }
        fun index(row: TvDetailRow): Int = when (row) {
            TvDetailRow.Hero -> 0
            TvDetailRow.Episodes -> 1
            TvDetailRow.Recommendations -> if (detail.episodes.isEmpty()) 1 else 2
        }
        LandOnItem(scroll, if (focus?.related == true && extras.recommendations.isNotEmpty()) index(TvDetailRow.Recommendations) else null)
        fun focusRow(row: TvDetailRow) {
            activeRow = row
            sectionScroll.focus(index(row))
        }
        fun returnHero() {
            activeRow = TvDetailRow.Hero; episodeMode = false
            sectionScroll.focus(0, force = true) { if (activeRow == TvDetailRow.Hero) playFocus.requestFocus() }
        }
        fun focusEpisodes(landing: ShelfLanding = ShelfLanding.Any) {
            if (detail.episodes.isEmpty()) { returnHero(); return }
            activeRow = TvDetailRow.Episodes; episodeMode = true
            sectionScroll.focus(index(TvDetailRow.Episodes), force = true)
            scope.launch {
                repeat(TV_FOCUS_RETRY_FRAMES) {
                    withFrameNanos { }
                    if (activeRow != TvDetailRow.Episodes) return@launch
                    when (shelfFocus.request?.invoke(landing)) {
                        ShelfFocus.Focused -> return@launch
                        ShelfFocus.Missing -> { returnHero(); return@launch }
                        ShelfFocus.Pending, null -> Unit
                    }
                }
                if (landing != ShelfLanding.Any && activeRow == TvDetailRow.Episodes) returnHero()
            }
        }
        fun focusRecommendations() {
            if (extras.recommendations.isEmpty()) { returnHero(); return }
            activeRow = TvDetailRow.Recommendations; episodeMode = false
            sectionScroll.focus(index(TvDetailRow.Recommendations), force = true)
            scope.launch {
                repeat(TV_FOCUS_RETRY_FRAMES) {
                    withFrameNanos { }
                    if (activeRow != TvDetailRow.Recommendations || relatedFocus.requestPlacedFocus()) return@launch
                }
                if (activeRow == TvDetailRow.Recommendations) returnHero()
            }
        }
        LaunchedEffect(card?.identity, shown, focus?.related) {
            if (!shown) { entry.placed = false; return@LaunchedEffect }
            val firstLook = !seen
            seen = true
            if (focus?.related == true && extras.recommendations.isNotEmpty()) {
                entry.placed = true
                focusRecommendations()
                return@LaunchedEffect
            }
            if (entry.placed) return@LaunchedEffect
            entry.placed = true
            when {
                firstLook -> when {
                    resume != null -> focusEpisodes(ShelfLanding.Resume)
                    focus != null -> focusEpisodes(ShelfLanding.Focus)
                    else -> returnHero()
                }
                activeRow == TvDetailRow.Episodes -> focusEpisodes(ShelfLanding.Return)
                activeRow == TvDetailRow.Recommendations -> focusRecommendations()
                else -> returnHero()
            }
        }
        key(card?.identity) {
            TvDetailBackdrop(card, scale) { offset(scroll.firstVisibleItemIndex) + scroll.firstVisibleItemScrollOffset }
        }

        LazyColumn(state = scroll, sectionControlled = true, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp * scale)) {
            if (detail != null) {
                item(key = "hero") {
                    Column(Modifier.onSizeChanged { heroHeight = it.height }) {
                        val directPlay = detail.item.direct_play || extras.resume?.direct_play == true
                        TvDetailHero(detail.item, extras, scale,
                            play = { sources(extras.resume ?: detail.item) },
                            save = { save(detail.item) }, saved = saved,
                            trailer = { notice = "No trailer is available for this title." },
                            restart = playFromStart?.let { start -> { start(extras.resume ?: detail.item) } }, first = playFocus,
                            down = null, requestInitialFocus = requestInitialFocus && entry.first && activeRow == TvDetailRow.Hero,
                            downAction = if (detail.episodes.isEmpty()) null else ({ focusEpisodes() }),
                            hold = if (directPlay) null else ({ chooseSource(extras.resume ?: detail.item) }),
                            chooseSource = if (directPlay) null else ({ chooseSource(extras.resume ?: detail.item) }),
                            sourcePreview = sourcePreview)
                        if (failures.isNotEmpty() && !busy && error == null) {
                            AddonFailureNotice(failures, null, Modifier.padding(start = 96.dp * scale, top = 16.dp * scale),
                                television = true, scale = scale)
                        }
                    }
                }
                when {
                    !busy && error != null -> item(key = "failure") {
                        DetailInlineFailure(error, retry, Modifier.padding(horizontal = 96.dp * scale, vertical = 32.dp * scale))
                    }
                    busy -> item(key = "skeleton") { TvDetailBelowSkeleton(scale) }
                    else -> {
                        if (detail.episodes.isNotEmpty()) item(key = "episodes") {
                            val openEpisode: (Card) -> Unit = { episode ->
                                if (episode.direct_play || detail.item.direct_play) sources(episode.copy(direct_play = true))
                                else chooseSource(episode)
                            }
                            TvEpisodeShelf(detail.item, detail.episodes, scale, openEpisode,
                                focused = { episodeMode = true; focusRow(TvDetailRow.Episodes) }, expanded = episodeMode,
                                resume = resume, modifier = Modifier.onSizeChanged { episodesHeight = it.height },
                                returnToHero = ::returnHero, seasonIndex = detail.seasons, nextCursor = detail.next_cursor,
                                busy = busy, loadPage = loadPage, focus = shelfFocus, paging = shown, detailFocus = focus,
                                pageError = pageError, retryPage = retryPage)
                        }
                        if (extras.recommendations.isNotEmpty()) item(key = "recommendations") {
                            TvRecommendationShelf(detail.item, extras.recommendations, scale, open,
                                focused = { focusRow(TvDetailRow.Recommendations) },
                                up = { if (detail.episodes.isEmpty()) returnHero() else focusEpisodes() },
                                first = relatedFocus, pinned = activeRow == TvDetailRow.Recommendations,
                                pinnedHeight = maxHeight - 96.dp * scale)
                        }
                    }
                }
            }
        }

        notice?.let { message -> TvNoticeDialog(scale, "Title options", message, onDismiss = { notice = null }) }
    }
}


@Composable
private fun TvDetailUnavailable(error: String?, scale: Float, back: (() -> Unit)?, retry: (() -> Unit)?) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(30) { if (runCatching { focus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect; withFrameNanos { } } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val s = maxWidth / 1920.dp
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp * s)) {
            Text("This title couldn’t load", fontSize = (40 * s).sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Text(error ?: "The provider didn’t return this title’s details.", color = Palette.secondary,
                fontSize = (24 * s).sp, lineHeight = (34 * s).sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.widthIn(max = 900.dp * s))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp * s)) {
                retry?.let { again ->
                    org.viptv.app.components.TvAction(Modifier.height(72.dp * s).width(300.dp * s), s, primary = true, ring = false,
                        requester = focus, activate = again, contentPadding = PaddingValues(horizontal = 24.dp * s)) {
                        Text("Try again", color = it, fontSize = (24 * s).sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    }
                }
                back?.let { leave ->
                    org.viptv.app.components.TvAction(Modifier.height(72.dp * s).width(300.dp * s), s, primary = retry == null, ring = false,
                        requester = if (retry == null) focus else null, activate = leave, contentPadding = PaddingValues(horizontal = 24.dp * s)) {
                        Text("Go back", color = it, fontSize = (24 * s).sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    }
                }
            }
        }
    }
}
