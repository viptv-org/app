package org.viptv.app.features.details

import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.launch
import org.viptv.app.connection.DetailFocus
import org.viptv.engine.wire.AddonFailure
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.app.components.AddonFailureNotice
import org.viptv.app.components.TextButton
import org.viptv.app.components.requestPlacedFocus
import org.viptv.app.components.LandOnItem
import org.viptv.app.components.rememberTvStandIn
import org.viptv.app.components.retryState
import org.viptv.app.features.settings.TvNoticeDialog
import org.viptv.app.state.DetailSourcePreview

internal enum class TvDetailRow { Hero, Failure, Episodes, Recommendations }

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
    if (detail == null) { TvDetailsWithoutTitle(busy, error, back, retry); return }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        val card = detail?.item
        val resume = remember(detail, continuing) { detailResume(detail, continuing) }
        val scroll = rememberDetailListState(card)
        val scope = rememberCoroutineScope()
        val playFocus = remember { FocusRequester() }
        val failureFocus = remember { FocusRequester() }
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
            TvDetailRow.Failure, TvDetailRow.Episodes -> 1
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
        fun landFirst() = when {
            resume != null -> focusEpisodes(ShelfLanding.Resume)
            focus != null -> focusEpisodes(ShelfLanding.Focus)
            else -> returnHero()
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
        fun focusFailure() {
            activeRow = TvDetailRow.Failure; episodeMode = false
            sectionScroll.focus(index(TvDetailRow.Failure), force = true)
            scope.launch {
                repeat(TV_FOCUS_RETRY_FRAMES) {
                    withFrameNanos { }
                    if (activeRow != TvDetailRow.Failure || failureFocus.requestPlacedFocus()) return@launch
                }
                if (activeRow == TvDetailRow.Failure) returnHero()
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
                firstLook -> landFirst()
                activeRow == TvDetailRow.Episodes -> focusEpisodes(ShelfLanding.Return)
                activeRow == TvDetailRow.Recommendations -> focusRecommendations()
                else -> returnHero()
            }
        }
        val standIn = rememberTvStandIn(retryState(error != null && retry != null, busy), page = card?.identity, failure = failureFocus) {
            playFocus.requestPlacedFocus()
            landFirst()
        }
        val belowHero = Modifier.onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionUp) { returnHero(); true } else false
        }
        val activeRowLeft = shown && !busy && when (activeRow) {
            TvDetailRow.Hero -> false
            TvDetailRow.Failure -> error == null && !standIn.held
            TvDetailRow.Episodes -> error != null || detail.episodes.isEmpty()
            TvDetailRow.Recommendations -> error != null || extras.recommendations.isEmpty()
        }
        LaunchedEffect(activeRowLeft) { if (activeRowLeft) returnHero() }
        key(card?.identity) {
            TvDetailBackdrop(card, scale) { offset(scroll.firstVisibleItemIndex) + scroll.firstVisibleItemScrollOffset }
        }

        LazyColumn(state = scroll, sections = sectionScroll, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp * scale)) {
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
                            downAction = when {
                                !busy && error != null -> if (retry == null) null else ({ focusFailure() })
                                detail.episodes.isEmpty() -> null
                                else -> ({ focusEpisodes() })
                            },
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
                        DetailInlineFailure(error, retry, standIn.watch().padding(horizontal = 96.dp * scale, vertical = 32.dp * scale).then(belowHero),
                            television = true, scale = scale, requester = failureFocus)
                    }
                    busy -> item(key = "skeleton") {
                        TvDetailBelowSkeleton(scale, standIn.placeholder?.then(belowHero)?.onFocusChanged {
                            if (it.isFocused) { activeRow = TvDetailRow.Failure; sectionScroll.focus(index(TvDetailRow.Failure), force = true) }
                        })
                    }
                    else -> {
                        if (detail.episodes.isNotEmpty()) item(key = "episodes") {
                            val openEpisode: (Card) -> Unit = { episode ->
                                if (episode.direct_play || detail.item.direct_play) sources(episode.copy(direct_play = true))
                                else chooseSource(episode)
                            }
                            TvEpisodeShelf(detail.item, detail.episodes, scale, openEpisode,
                                focused = { episodeMode = true; focusRow(TvDetailRow.Episodes) }, expanded = episodeMode,
                                resume = resume, modifier = Modifier.onSizeChanged { episodesHeight = it.height },
                                returnToHero = { returnHero() }, seasonIndex = detail.seasons, nextCursor = detail.next_cursor,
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
private fun TvDetailsWithoutTitle(busy: Boolean, error: String?, back: (() -> Unit)?, retry: (() -> Unit)?) {
    val standIn = rememberTvStandIn(retryState(failed = true, busy)) { }
    if (busy) DetailLoadingLayout(true, remote = standIn.placeholder)
    else Box(standIn.watch()) { DetailUnavailable(error, back, retry, television = true) }
}
