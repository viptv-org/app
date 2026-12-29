package org.viptv.app.features.home

import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.components.DesktopBreakpoints
import org.viptv.app.components.ListPageState
import org.viptv.app.components.rememberListEntrance
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.pageGutter
import org.viptv.app.state.RowSeeAll
import org.viptv.app.state.owner
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.LocalListRemoval
import org.viptv.app.features.continuewatching.ContinueWatchingRemoval
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.*

@Composable
fun HomeScreen(home: HomeSnapshot?, television: Boolean, open: (Card) -> Unit, retry: () -> Unit, desktopChrome: Boolean = false, play: (Card) -> Unit = open, tablet: Boolean = false, navigate: (org.viptv.app.state.Screen) -> Unit = {}, browser: Boolean = false, profile: org.viptv.app.connection.Profile? = null, save: (Card) -> Unit = {}, saved: (Card) -> Boolean = { false }, backChanged: ((() -> Unit)?) -> Unit = {}, busy: Boolean = home == null, error: String? = null,
    summaryCards: Map<String, Card> = emptyMap(), enrichSummary: (Card) -> Unit = {},
    heroRotates: Boolean = true, heroCovered: Boolean = false, heroShown: MutableState<String?>? = null,
    seeAllFor: (HomeRow) -> RowSeeAll? = { null }, openSeeAll: (RowSeeAll) -> Unit = {},
    moreRow: ((String) -> Unit)? = null, rowBusy: Set<String> = emptySet(), rowErrors: Map<String, String> = emptyMap(),
    removeContinueWatching: ((Card) -> Unit)? = null) {
    if (television) {
        TvHomeScreen(home, open, play, retry, navigate, profile, summaryCards = summaryCards, save = save, saved = saved, backChanged = backChanged, busy = busy, error = error, enrichSummary = enrichSummary, heroCovered = heroCovered, heroShown = heroShown,
            moreRow = moreRow, rowBusy = rowBusy, rowErrors = rowErrors,
            seeAllFor = seeAllFor, openSeeAll = openSeeAll, removeContinueWatching = removeContinueWatching)
        return
    }
    val removal = remember(removeContinueWatching) { ContinueWatchingRemoval(removeContinueWatching) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        removal.leaving.RevealOnReturn()
        val entrance = rememberListEntrance(home != null)
        val compact = maxWidth < 640.dp && !television
        val pageState = homePageState(home, busy, error)
        if (pageState == ListPageState.Failed || pageState == ListPageState.Empty) {
            HomeStatus(home, error, busy, retry, navigate, Modifier, compact = compact)
            return@BoxWithConstraints
        }
        val scale = if (television) maxWidth / 1920.dp else 1f
        val gutter = pageGutter(television, tablet, browser, maxWidth)
        val viewportHeight = maxHeight
        val phone = compact && !desktopChrome && !tablet
        val horizon = !tablet && maxWidth >= DesktopBreakpoints.heroStackMax
        val carousel = rememberHeroCarousel(home?.featured.orEmpty().ifEmpty { listOfNotNull(home?.hero) },
            heroRotates, home?.scope?.owner(), covered = heroCovered, kept = heroShown, deferPrefetch = phone || horizon)
        // Without a content type that changes with it, a resize draws the hero and the rows at the old size for one frame.
        val pageSize = maxWidth to maxHeight
        val shelves = rememberPageListState()
        val hero = carousel.card
        if (phone || desktopChrome) KeepStartOnHeroArrival(shelves, hero != null)
        LazyColumn(state = shelves, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp * scale)) {
            if (busy && home != null) item(key = "refreshing") {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = gutter), color = Palette.accent)
            }
            if (hero != null) item(key = "hero", contentType = pageSize) {
                if (horizon) {
                    HorizonHero(hero, carousel, viewportHeight, gutter, open, play, save, saved)
                } else if (phone) {
                    PhoneHero(hero, play, save, saved(hero), carousel, open)
                } else Box(Modifier.fillMaxWidth()) {
                    if (!tablet) hero.landscape?.let { HomeBackdrop(it) }
                    Box(Modifier.padding(horizontal = if (tablet) 0.dp else gutter)
                        .padding(top = if (tablet || browser) 0.dp else 12.dp)) {
                        Hero(hero, false, television, open, play, tablet, navigate, browser, save, saved(hero),
                            carousel, viewportHeight = viewportHeight, label = "Featured")
                    }
                }
            }
            if (pageState == ListPageState.Loading) item(key = "skeleton") {
                HomeSkeleton(compact, tablet, browser, gutter, viewportHeight, progressCards = phone || horizon)
            }
            if (home != null) {
                val visibleRows = home.rows.filter {
                    it.state == RowState.PENDING || (it.state == RowState.READY && it.cards.isNotEmpty())
                }
                items(visibleRows, key = { it.id }, contentType = { (if (it.id == CONTINUE_ROW) "continue" else "catalog") to pageSize }) { row ->
                    CompositionLocalProvider(LocalListRemoval provides if (row.id == CONTINUE_ROW) removal.offer else LocalListRemoval.current) {
                        HomeCatalogRow(row, compact, television, Modifier,
                            {}, open, scale, tablet, browser, play, gutter = gutter, seeAllFor = seeAllFor, openSeeAll = openSeeAll,
                            entrance = entrance,
                            more = moreRow, appending = row.id in rowBusy, appendError = rowErrors[row.id],
                            leaving = removal.leaving.takeIf { row.id == CONTINUE_ROW }, progressCards = phone || horizon)
                    }
                }
            }
        }
        removal.confirmation(television = false)
    }
}
