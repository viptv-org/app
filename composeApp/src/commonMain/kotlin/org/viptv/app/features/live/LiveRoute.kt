package org.viptv.app.features.live

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.viptv.app.components.ServerMessages
import org.viptv.app.components.rememberUnreadAccess
import org.viptv.app.state.*
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Availability

internal class LiveGuidePlayer(val playing: String, val window: (LayoutCoordinates) -> Unit, val resume: () -> Unit, val tune: (String) -> Unit)

@Composable
internal fun LiveRoute(state: ApplicationState, controller: ApplicationController, television: Boolean, player: LiveGuidePlayer? = null) {
    var clock by remember { mutableStateOf(liveClock()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); clock = liveClock() } }
    var organizeOpen by remember { mutableStateOf(false) }
    val managesSources = state.accountAccess?.managesSources ?: state.managesOwnIntegrations
    val unread = rememberUnreadAccess(state, controller).sources
    LaunchedEffect(unread?.asked) { if (unread?.asked == false) controller.askForAccountAccess() }
    val organizable = !state.localMode && state.livePage?.connections.orEmpty().isNotEmpty()
    val canManageLiveOrganize = organizable && managesSources
    LaunchedEffect(canManageLiveOrganize) {
        if (!canManageLiveOrganize) organizeOpen = false
    }
    if (organizeOpen && canManageLiveOrganize && player == null) {
        if (television) {
            TvLiveOrganizeScreen(
                state = state.liveOrganize,
                onClose = { organizeOpen = false },
                onRefresh = controller::loadLiveOrganize,
                onUpdateSettings = controller::updateLiveViewSettings,
                onToggleCategory = controller::toggleLiveCategoryHidden,
                onBulkSetHidden = controller::bulkSetLiveCategoriesHidden,
                onPreviewLineup = { id, sensitivity, preserve -> controller.previewLiveLineup(id, sensitivity, preserve) },
                onApplyLineup = { id, sensitivity, preserve -> controller.applyLiveLineup(id, sensitivity, preserve) },
                onStartHealthCheck = { controller.startLiveHealthCheck() },
                onRefreshHealthCheck = controller::askForLiveHealth,
                onPollHealthCheck = controller::pollLiveHealth,
                onRunEpgHeal = controller::runLiveEpgHeal,
                onCancelHealthCheck = controller::cancelLiveHealthCheck,
            )
        } else {
            LiveOrganizeScreen(
                state = state.liveOrganize,
                onClose = { organizeOpen = false },
                onRefresh = controller::loadLiveOrganize,
                onUpdateSettings = controller::updateLiveViewSettings,
                onToggleCategory = controller::toggleLiveCategoryHidden,
                onBulkSetHidden = controller::bulkSetLiveCategoriesHidden,
                onRenameCategory = controller::renameLiveCategory,
                onPreviewLineup = { id, sensitivity, preserve -> controller.previewLiveLineup(id, sensitivity, preserve) },
                onApplyLineup = { id, sensitivity, preserve -> controller.applyLiveLineup(id, sensitivity, preserve) },
                onCreateCustomCategory = { name, saved -> controller.createLiveCustomCategory(name, onSaved = saved) },
                onDeleteCustomCategory = controller::deleteLiveCustomCategory,
                onStartHealthCheck = { controller.startLiveHealthCheck() },
                onRefreshHealthCheck = controller::askForLiveHealth,
                onPollHealthCheck = controller::pollLiveHealth,
                onRunEpgHeal = controller::runLiveEpgHeal,
                onPinEpg = controller::pinLiveEpg,
                onStartHealthCheckScoped = { scope -> controller.startLiveHealthCheck(scope = scope) },
                onCancelHealthCheck = controller::cancelLiveHealthCheck,
            )
        }
        return
    }
    fun shown(channels: List<org.viptv.engine.wire.LiveChannel>) = channels.mapIndexed { index, channel ->
        LiveChannel(channel.card, number = (channel.number.takeIf { it > 0 } ?: (index + 1L)).toString(), category = channel.group_name, id = channel.id,
            connectionId = channel.connection_id, groupId = channel.group_id, favorite = state.isLiveFavorite(channel.id),
            emptySlot = liveEmptyEventSlot(channel.card.title) || state.liveGuides[channel.id]?.reason == LiveNothingScheduled, displayName = channel.display_name,
            sourceCount = channel.source_count, qualityLabel = channel.quality_label, health = channel.health, epgSource = channel.epg_source,
            programs = state.liveGuides[channel.id]?.programs.orEmpty().map { it.toLiveProgram(clock) })
    }
    val channels = shown(state.livePage?.channels.orEmpty())
    val recentChannels = shown(state.liveRecent)
    val search = state.liveQuery.search.orEmpty()
    val filtered = state.liveFavoritesOnly || state.liveQuery.group_id != null || search.isNotBlank()
    val spread = liveSpread(state.livePage, state.busy, filtered)
    if (spread == LiveSpread.NoSource) {
        LiveNoSourcePage(television, state.accountAccess, state.localMode, state.liveSetupReturnFocus,
            setUp = { controller.openLiveSetup(LiveSourceIntegrationsSection) },
            addons = { controller.openLiveSetup(LiveAddonsSection) },
            requestAccess = controller::loadLiveAccountAccess,
            focusTaken = controller::consumeLiveSetupFocus, unread = unread)
        return
    }
    if (spread == LiveSpread.NoChannels || spread == LiveSpread.Failed) LaunchedEffect(Unit) { controller.loadLiveAccountAccess() }
    CompositionLocalProvider(LocalLiveClock provides clock) {
        Box(Modifier.fillMaxSize()) {
            val empty = channels.isEmpty()
            val emptyReason = if (empty) state.livePage?.reason?.let { ServerMessages.human(it, ServerMessages.LIVE_REASON) } ?: state.error
                else state.livePage?.takeIf { it.channels.isEmpty() }?.reason?.let { ServerMessages.human(it, ServerMessages.LIVE_REASON) }
            val guide = state.liveGuideChannel?.let(state.liveGuides::get)
            val notice = if (empty) null else state.error ?: state.liveFavoriteError ?: guide?.reason?.let { ServerMessages.human(it, ServerMessages.LIVE_REASON) }
            val retry: (() -> Unit)? = when {
                state.error != null -> controller::refreshLive
                state.liveFavoriteError != null && state.liveFavoritesCanRetry -> controller::refreshLiveFavorites
                state.liveFavoriteError != null -> null
                state.livePage?.availability == Availability.TEMPORARILYUNAVAILABLE -> controller::refreshLive
                guide?.availability == Availability.TEMPORARILYUNAVAILABLE -> controller::retryLiveGuide
                else -> null
            }
            val mayManageSources = state.localMode || managesSources
            val openOrganize: (() -> Unit)? = if (player == null && canManageLiveOrganize) ({
                organizeOpen = true
                controller.loadLiveOrganize()
            }) else null
            val modeSummary = state.livePage?.let { page ->
                LiveModeSummary(
                    mode = page.mode,
                    lineupLabel = liveLineupDisplayName(page.lineup_id ?: state.liveOrganize.settings.activeLineupId, state.liveOrganize.presets),
                    hiddenGroupCount = page.hidden_group_count ?: 0L,
                )
            }?.takeIf { it.subtitle != null }
            val watch: (LiveChannel) -> Unit = if (player == null) ({ controller.playLive(it.id) })
                else ({ if (it.id == player.playing) player.resume() else player.tune(it.id) })
            val chooseSources: ((LiveChannel) -> Unit)? = if (player == null) ({ controller.chooseLiveSources(it.id) }) else null
            LiveScreen(channels, television, if (channels.isNotEmpty()) 0 else null, clock.nowMinute, watch,
                groupLabels = state.livePage?.groups.orEmpty().associate { it.id to it.label }, groupChanged = controller::filterLive,
                more = if (state.livePage?.next_cursor != null && (!state.liveFavoritesOnly || state.liveFavorites.any { id -> state.livePage.channels.none { it.id == id } })) controller::moreLive else null, busy = state.busy,
                favoriteChanged = if (state.liveFavoritesAvailable) ({
                    if (player == null) controller.toggleLiveFavorite(it.id) else controller.togglePlayerGuideFavorite(it.id)
                }) else null,
                favoritesOnly = state.liveFavoritesOnly, favoritesFilter = if (state.liveFavoritesAvailable) controller::filterLiveFavorites else null,
                sources = state.livePage?.connections.orEmpty().filter { it.enabled }.associate { it.id to it.name }, selectedSource = state.liveQuery.connection_id,
                sourceChanged = controller::selectLiveConnection, spread = spread,
                noChannelsReason = emptyReason,
                noChannelsRetry = retry, sourceIntegrations = if (mayManageSources) ({ controller.openLiveSetup(LiveSourceIntegrationsSection) }) else null,
                statusNotice = notice, noticeRetry = retry, pageError = state.livePageError,
                unreadAccess = unread?.takeIf { it.asked && (empty || organizable && player == null) },
                search = search, searchChanged = controller::searchLive, recent = state.selectedProfile?.let(controller.sourceMemory::recentChannels).orEmpty(),
                recentChannels = recentChannels, recentWanted = controller::loadLiveRecent,
                guidesWanted = { rows -> controller.loadLiveGuides(rows.map { it.id }) },
                playing = player?.let { guide -> channels.find { it.id == guide.playing } ?: recentChannels.find { it.id == guide.playing } },
                video = player?.let { guide -> { modifier -> Box(modifier.onGloballyPositioned(guide.window)) } },
                resume = player?.resume ?: {},
                organize = openOrganize,
                modeSummary = modeSummary,
                chooseSources = chooseSources,
                group = state.liveQuery.group_id)
            if (state.busy || state.liveGuideLoading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.accent)
        }
    }
}
