package org.viptv.app.features.details

import org.viptv.app.components.FocusLazyRow as LazyRow
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import org.viptv.app.components.*
import org.viptv.app.connection.DetailFocus
import org.viptv.app.connection.epochMillis
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import kotlinx.coroutines.launch
import org.viptv.app.connection.episodeUpcoming
import org.viptv.app.connection.lastReleasedOrder

internal enum class ShelfFocus {
    Focused,
    Pending,
    Missing,
}

internal enum class ShelfLanding {
    Any,
    Return,
    Resume,
    Focus,
}

internal class ShelfFocusHandle { var request: ((landing: ShelfLanding) -> ShelfFocus)? = null }

internal const val TV_FOCUS_RETRY_FRAMES = 32
internal const val TV_DETAIL_EPISODES_TAG = "tv-detail-episodes"

@Composable
internal fun TvEpisodeShelf(parent: Card, episodes: List<Card>, scale: Float, play: (Card) -> Unit,
    focused: () -> Unit, expanded: Boolean, resume: DetailResume?, returnToHero: () -> Unit,
    seasonIndex: List<org.viptv.engine.wire.EpisodeSeason> = emptyList(), nextCursor: String? = null,
    busy: Boolean = false, loadPage: (Long) -> Unit = {}, focus: ShelfFocusHandle = remember { ShelfFocusHandle() },
    paging: Boolean = true, detailFocus: DetailFocus? = null, pageError: String? = null, retryPage: (() -> Unit)? = null,
    modifier: Modifier = Modifier) {
    val groups = remember(episodes, seasonIndex) { detailSeasons(episodes, seasonIndex) }
    val airDateNow = remember { epochMillis() }
    val latestReleased = remember(episodes) { lastReleasedOrder(episodes, airDateNow) }
    val seasons = groups.map { it.number }
    var kept by rememberSaveable(parent.provider_id, parent.identity.kind, parent.identity.id) { mutableStateOf(false) }
    var selected by rememberSaveable(parent.provider_id, parent.identity.kind, parent.identity.id) { mutableStateOf<Long?>(null) }
    val focusSeason = detailFocus.seasonIn(groups)
    val seasonPicked = LocalDetailSeasonPicked.current
    val activeSeason = when {
        kept && selected in seasons -> selected
        focusSeason != null -> focusSeason.number
        resume != null && resume.season in seasons -> resume.season
        else -> seasons.firstOrNull { (it ?: 0L) > 0L } ?: seasons.firstOrNull()
    }
    val group = groups.find { it.number == activeSeason }
    val visible = group?.episodes.orEmpty()
    val focusIndex = detailFocus.episodeIn(activeSeason, visible)
    var lastFocused by rememberSaveable(parent.provider_id, parent.identity.id, activeSeason) { mutableStateOf<String?>(null) }
    val episodeRows = key(parent.identity, activeSeason) { rememberPageListState() }
    var landed by remember(parent.identity) { mutableStateOf(false) }
    val landingIndex = visible.indexOfFirst { episodeKey(it) == lastFocused }.takeIf { it >= 0 } ?: resume.indexIn(visible) ?: focusIndex
    LaunchedEffect(episodeRows, landingIndex) {
        if (landingIndex == null || landed) return@LaunchedEffect
        episodeRows.requestScrollToItem(landingIndex)
        landed = true; kept = true; selected = activeSeason
    }
    val seasonFocus = remember { FocusRequester() }
    val targets = remember(parent.identity, activeSeason) { mutableMapOf<String, FocusRequester>() }
    var selectorHasFocus by remember { mutableStateOf(false) }
    var entrySequence by remember { mutableIntStateOf(0) }
    var pendingEntry by remember(parent.identity) { mutableStateOf<Pair<Long?, Int>?>(null) }
    fun focusEpisode(): Boolean = targets[lastFocused]?.requestPlacedFocus() == true ||
        targets[visible.find { resume?.matches(it) == true }?.let(::episodeKey)]?.requestPlacedFocus() == true ||
        targets[focusIndex?.let { visible.getOrNull(it) }?.let(::episodeKey)]?.requestPlacedFocus() == true ||
        visible.firstNotNullOfOrNull { targets[episodeKey(it)] }?.requestPlacedFocus() == true
    val scope = rememberCoroutineScope()
    val jumpChip = remember { FocusRequester() }
    var jumpOpen by remember(parent.provider_id, parent.identity, activeSeason) { mutableStateOf(false) }
    var jumpTarget by remember(parent.provider_id, parent.identity, activeSeason) { mutableStateOf<EpisodeJumpTarget?>(null) }
    var chipRestore by remember { mutableIntStateOf(0) }
    fun jump(input: String): Boolean {
        val index = episodeJumpIndex(visible, activeSeason, input) ?: return false
        jumpOpen = false
        jumpTarget = EpisodeJumpTarget(episodeKey(visible[index]), index)
        return true
    }
    LaunchedEffect(jumpTarget, episodeRows) {
        val target = jumpTarget ?: return@LaunchedEffect
        episodeRows.requestScrollToItem(target.index)
        repeat(TV_FOCUS_RETRY_FRAMES) {
            if (targets[target.key]?.requestPlacedFocus() == true) { jumpTarget = null; return@LaunchedEffect }
            withFrameNanos { }
        }
        jumpTarget = null
    }
    LaunchedEffect(chipRestore) {
        if (chipRestore == 0) return@LaunchedEffect
        repeat(TV_FOCUS_RETRY_FRAMES) {
            if (jumpChip.requestPlacedFocus()) return@LaunchedEffect
            withFrameNanos { }
        }
    }
    fun requestFocus(landing: ShelfLanding): ShelfFocus {
        if (landing == ShelfLanding.Any) return if (focusEpisode() || seasonFocus.requestPlacedFocus()) ShelfFocus.Focused else ShelfFocus.Pending
        val index = when (landing) {
            ShelfLanding.Resume -> resume.indexIn(visible) ?: focusIndex
            ShelfLanding.Focus -> focusIndex ?: visible.indices.firstOrNull()
            ShelfLanding.Return, ShelfLanding.Any -> landingIndex
        } ?: return ShelfFocus.Missing
        if (targets[episodeKey(visible[index])]?.requestPlacedFocus() == true) return ShelfFocus.Focused
        if (episodeRows.layoutInfo.visibleItemsInfo.none { it.index == index }) scope.launch { episodeRows.scrollToItem(index) }
        return ShelfFocus.Pending
    }
    fun enterEpisodes(): Boolean {
        val wanted = selected.takeIf { it in seasons } ?: activeSeason
        if (wanted == activeSeason && focusEpisode()) { pendingEntry = null; return true }
        if (wanted == activeSeason && visible.isEmpty() && !busy && group?.nextOffset == null && nextCursor == null) return false
        pendingEntry = wanted to ++entrySequence
        return true
    }
    LaunchedEffect(pendingEntry, activeSeason, visible, selectorHasFocus) {
        val pending = pendingEntry ?: return@LaunchedEffect
        if (!selectorHasFocus || pending.first != activeSeason || visible.isEmpty()) return@LaunchedEffect
        repeat(TV_FOCUS_RETRY_FRAMES) {
            withFrameNanos { }
            if (pendingEntry != pending || !selectorHasFocus) return@LaunchedEffect
            if (focusEpisode()) { pendingEntry = null; return@LaunchedEffect }
        }
    }
    var asked by remember(parent.identity, activeSeason) { mutableStateOf<Int?>(null) }
    val nextPage = rememberTvStandIn(when {
        pageError != null -> ListPageState.Failed
        asked == visible.size && (group?.nextOffset ?: nextCursor) != null -> ListPageState.Loading
        else -> ListPageState.Content
    }, page = parent.identity to activeSeason) {
        val index = (asked ?: 0).coerceAtMost(visible.lastIndex)
        visible.getOrNull(index)?.let { jumpTarget = EpisodeJumpTarget(episodeKey(it), index) }
    }
    AutomaticEpisodes(group, nextCursor, busy, loadPage, enabled = paging, scopeKey = parent.provider_id to parent.identity)
    SideEffect { focus.request = { requestFocus(it) } }
    DisposableEffect(parent.identity, focus) { onDispose { focus.request = null } }
    BoxWithConstraints(modifier.fillMaxWidth().testTag(TV_DETAIL_EPISODES_TAG)) {

        Column(Modifier.fillMaxWidth().heightIn(min = if (expanded) 656.dp * scale else 460.dp * scale)) {
            if (expanded) TvDetailSectionHeader(parent.title, scale)
            TvSeasonSelector(seasons, activeSeason, scale, seasonFocus, { enterEpisodes() },
                select = { season -> pendingEntry = null; kept = true; selected = season; seasonPicked(parent, season); groups.find { it.number == season }?.nextOffset?.let(loadPage) },
                returnHero = returnToHero, entered = focused,
                cancelEntry = { pendingEntry = null }, focusChanged = { selectorHasFocus = it; if (!it) pendingEntry = null },
                jumpFocus = jumpChip, openJump = if (visible.isEmpty()) null else ({ jumpOpen = true }))
            Spacer(Modifier.height((if (expanded) 30 else 20).dp * scale))

                LazyRow(state = episodeRows, modifier = Modifier.focusGroup(),
                    contentPadding = PaddingValues(start = 96.dp * scale), horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
                    itemsIndexed(visible, key = { _, episode -> episodeKey(episode) }) { index, episode ->
                        val requester = remember { FocusRequester() }
                        DisposableEffect(episodeKey(episode), targets) {
                            targets[episodeKey(episode)] = requester
                            onDispose { targets.remove(episodeKey(episode)) }
                        }
                        TvEpisodeCard(resume.shown(episode), scale, { play(episode) },
                            {
                                lastFocused = episodeKey(episode)
                                if (!kept) { kept = true; selected = activeSeason }
                                focused()
                            },
                            requester, seasonFocus, comingUp = episodeUpcoming(episode, latestReleased, airDateNow))
                    }
                    if (pageError != null || nextPage.waiting) item(key = "page-failure") {
                        TvEpisodePageFailure(scale, pageError, nextPage, retryPage?.let { again -> { asked = visible.size; again() } })
                    }
                }

        }
        if (jumpOpen && visible.isNotEmpty()) EpisodeJumpDialog(scale,
            dismiss = { jumpOpen = false; chipRestore++ }, submit = { jump(it) })
    }
}

@Composable
private fun TvEpisodePageFailure(scale: Float, message: String?, standIn: TvStandIn, retry: (() -> Unit)?) {
    Column(Modifier.width(448.dp * scale).padding(end = 24.dp * scale), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        message?.let { Text(it, color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        if (retry != null || standIn.waiting) TvFailureAction(if (standIn.waiting) "Loading…" else LOAD_RETRY, scale, standIn.watch(), activate = { retry?.invoke() })
    }
}
