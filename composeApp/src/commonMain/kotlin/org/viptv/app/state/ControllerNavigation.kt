package org.viptv.app.state

import org.viptv.app.connection.*
import org.viptv.app.features.sources.sourceSettingsSection
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.LiveQuery
import kotlinx.coroutines.CancellationException

fun ApplicationController.navigate(screen: Screen, record: Boolean = true, browse: BrowseQuery? = null) {
    transition(screen, record, browse, restore = null)
    if (screen == Screen.Search) loadTrendingSearches()
}

private fun ApplicationController.restoreScreen(entry: BackEntry) {
    if (entry.screen == Screen.Details && entry.detail != null) restoreDetailEntry(entry)
    else transition(entry.screen, record = false, browse = null, restore = entry)
}

private fun ApplicationController.restoreDetailEntry(entry: BackEntry) {
    val card = entry.detail ?: return
    cancelDetailPaging()
    cancelDetailSourcePreview()
    cancelSourceDetail()
    transition(Screen.Details, record = false, browse = null, restore = null)
    val cached = mutable.value.detail?.takeIf { it.ownsCard(card) && !mutable.value.detailShell }
    val navigation = navigationGeneration
    updateState { state ->
        state.copy(
            detailReturnScreen = entry.detailReturn ?: state.detailReturnScreen,
            detail = cached ?: DetailSnapshot(item = card, episodes = emptyList()),
            detailShell = cached == null,
            detailFocus = entry.season?.let(::DetailFocus),
            pickedDetailSeason = pickedSeason(card, entry.season),
            titleVisit = entry.visit ?: newTitleVisit(),
            detailFailures = if (cached != null) state.detailFailures else emptyList(),
            playTapTitle = null, detailFailure = null, detailRetryable = true,
            calendarEpisode = null,
        )
    }
    if (cached == null) runPage { readDetail(card, navigation, entry.season?.let(::DetailFocus)) }
    rememberNavigation()
}

private fun ApplicationController.transition(screen: Screen, record: Boolean, browse: BrowseQuery?, restore: BackEntry?) {
    val previousScreen = mutable.value.screen
    val playerSourceVisit = screen == Screen.Settings && mutable.value.playerSources && mutable.value.settingsReturnsToPlayer &&
        previousScreen == Screen.Player
    val navigation = ++navigationGeneration
    offlineLanding = false
    pageRequestJob?.let { pending ->
        pending.cancel()
        if (job === pending) {
            generation++
            updateState { it.copy(busy = false) }
        }
    }
    if (screen != Screen.Settings && mutable.value.parentTitles != null) closeParentTitles()
    if (screen != Screen.Settings && mutable.value.vodMatches != null) closeVodMatches()
    if (mutable.value.screen == Screen.Calendar && screen != Screen.Calendar) {
        generation++
        job?.cancel()
        updateState { it.copy(busy = false) }
    }
    if (screen != Screen.Details) cancelDetailPaging()
    if (screen !in DETAIL_SOURCE_PREVIEW_SCREENS) {
        cancelDetailSourcePreview()
        cancelSourceDetail()
        if (mutable.value.playTapTitle != null || mutable.value.detailFailure != null || mutable.value.detailShell)
            updateState { it.copy(playTapTitle = null, detailFailure = null, detail = if (it.detailShell) null else it.detail, detailShell = false) }
    }
    if (screen != Screen.Sources && !playerSourceVisit && mutable.value.findingSources) {
        generation++
        job?.cancel()
        updateState { it.copy(findingSources = false, busy = false) }
    }
    if (screen != Screen.Sources && screen != Screen.Player && !playerSourceVisit && mutable.value.openingSource != null) {
        cancelLiveRecovery()
        generation++
        job?.cancel()
        updateState { it.copy(openingSource = null, busy = false) }
    }
    val playerVisit = screen == Screen.Settings && mutable.value.settingsReturnsToPlayer &&
        previousScreen in listOf(Screen.Player, Screen.Settings)
    if (screen != Screen.Player && !playerVisit && (mutable.value.playback != null || mutable.value.liveReconnecting)) {
        cancelLiveRecovery()
        val live = mutable.value.playback?.live == true
        saveLeavingProgress(); job?.cancel(); releasePlaybackSession(); updateState { it.copy(playback = null) }
        afterPlayback(live)
    }
    if (screen != Screen.Player && screen != Screen.Sources && !playerVisit) subtitlePicks.end()
    if (screen != Screen.Player && screen != Screen.Sources && !playerVisit) speedPick.end()
    val recorded = when (previousScreen) {
        Screen.Sources -> mutable.value.sourceReturnScreen
        Screen.Details -> mutable.value.detailReturnScreen
        Screen.Player -> mutable.value.detailReturnScreen
        else -> previousScreen
    }
    updateState { state ->
        val history = if (record && screen != previousScreen)
            state.copy(navBack = (state.navBack + state.captureBackEntry(recorded)).takeLast(32), navForward = emptyList())
        else state
        val restored = restore?.let(history::restoreBackEntry) ?: history
        restored.copy(screen = screen, error = null, errorCode = null, detailRetryable = true,
            searchFocusResults = restored.searchFocusResults && screen == Screen.Search,
            systemSearch = if (screen == Screen.Search) restored.systemSearch else 0,
            pendingDetailSeason = restored.pendingDetailSeason.takeIf { screen == Screen.Search },
            leavePinFrom = restored.leavePinFrom.takeIf { screen == Screen.ProfilePin },
            pendingAction = null,
            settingsEntrySection = if (screen == Screen.Settings) restored.settingsEntrySection else null,
            settingsAddonTarget = if (screen == Screen.Settings) restored.settingsAddonTarget else null,
            liveSetupReturnFocus = restored.liveSetupReturnFocus && screen in listOf(Screen.Settings, Screen.Live),
            settingsReturnsToPlayer = playerVisit,
            settingsPage = if (screen == Screen.Settings && previousScreen == Screen.Settings) restored.settingsPage else null,
            newRecoveryCode = restored.newRecoveryCode.takeIf { screen == Screen.Settings }).withOwnRows()
    }
    recoverBackEntryLoads(screen, browse, navigation, restore)
    rememberNavigation()
}

// Back to a list screen restores its captured entry and skips the load that would reset filters, data and scroll.
private fun ApplicationController.recoverBackEntryLoads(screen: Screen, browse: BrowseQuery?, navigation: Long, restore: BackEntry?) {
    if (offlineStart) return
    val skip = restore != null && screen in restoredListScreens
    if (!skip && screen in listOf(Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime)) {
        val query = browse ?: BrowseQuery(screen.browseType ?: mutable.value.defaultDiscoverType())
        readBrowse(query) { if (browse != null) it.awaitingList(screen, browse) else it.awaitingBrowseTab(screen, query) }
    }
    if (screen == Screen.Home && mutable.value.policyRefreshNeeded) refresh()
    else if (screen == Screen.Home) freshen()
    if (screen != Screen.Live) { liveGuideJob?.cancel(); liveGuideBatchJob?.cancel() }
    if (!skip && screen == Screen.Live) readList(screen) { loadLive(LiveQuery(offset = 0)) }
    if (screen == Screen.Settings && connection?.browserSession != true) refreshAddons()
    if (!skip && screen == Screen.Library) readList(screen) { loadLibraryPage() }
    if (!skip && screen == Screen.ContinueWatching) loadContinueWatching(navigation)
    if (!skip && screen == Screen.Calendar) askCalendar()
    if (!skip && screen == Screen.History) loadHistory(navigation)
    if (skip || screen == Screen.Search) resumeAwaitingList()
}

internal fun ApplicationController.loadHistory(navigation: Long = navigationGeneration) {
    readList(Screen.History) { readHistory(navigation) }
    endWithPage()
}

internal suspend fun ApplicationController.readHistory(navigation: Long = navigationGeneration) {
    progressJob?.join()
    val profile = requireNotNull(mutable.value.selectedProfile)
    val rules = mutable.value.listingRules
    val start = readStart()
    val history = readCurrentPage(navigation) { local?.history(profile) ?: requireNotNull(connection).history(profile) } ?: return
    publishRead(start) { it.copy(history = history).listed(Screen.History, rules) }
}

fun ApplicationController.retryHistory() {
    if (mutable.value.screen == Screen.History && !reading(Screen.History)) loadHistory()
}

fun ApplicationController.backDetails() {
    cancelDetailPaging()
    generation++
    job?.cancel()
    val state = mutable.value
    val leaving = state.detail?.let { state.captureBackEntry(Screen.Details) }
    val previous = state.detailHistory.lastOrNull()
    if (previous != null) {
        val navigation = ++navigationGeneration
        cancelDetailSourcePreview()
        cancelSourceDetail()
        updateState { it.copy(detail = previous.detail, detailHistory = it.detailHistory.dropLast(1),
            navForward = leaving?.let(it.navForward::plus) ?: it.navForward,
            detailShell = previous.shell, detailFocus = previous.landing, detailFailures = previous.failures,
            pickedDetailSeason = pickedSeason(previous.detail.item, previous.pickedSeason), titleVisit = previous.visit,
            playTapTitle = null, detailFailure = null,
            busy = false, error = null, detailRetryable = true, pendingAction = null) }
        if (previous.shell) runPage { readDetail(previous.detail.item, navigation, previous.landing) }
    } else {
        updateState { it.copy(busy = false, pendingAction = null, navForward = leaving?.let(it.navForward::plus) ?: it.navForward) }
        returnTo(mutable.value.detailReturnScreen)
    }
    rememberNavigation()
}

fun ApplicationController.backSources() {
    subtitlePicks.end()
    speedPick.end()
    sourcePreviewSession?.adopted = false
    val awaitingTitle = mutable.value.let { it.playTapTitle != null && it.detail == null && it.sourceReturnScreen == Screen.Details }
    cancelLiveRecovery()
    generation++; job?.cancel()
    clearBestMatchSession()
    cancelDownloadGrace()
    if (!awaitingTitle) cancelSourceDetail()
    updateState { state ->
        state.copy(screen = state.sourceReturnScreen, pickerDownload = null, busy = false, findingSources = false, openingSource = null, sourcesStartOver = false,
            sourcesForDownload = false, sourcesForCast = false,
            pendingAction = null, error = state.error.takeIf { awaitingTitle }, detailRetryable = if (awaitingTitle) state.detailRetryable else true)
    }
    resumeAwaitingList()
    if (mutable.value.let { it.screen == Screen.Details && it.detailShell && it.playTapTitle == null }) retryDetails()
    rememberNavigation()
}

fun ApplicationController.navigateBack() {
    val state = mutable.value
    if (state.screen == Screen.Sources && state.sourcesForCast) { backSources(); return }
    if (cast.state.value.expanded) { cast.collapse(); return }
    if (backWithinSettings()) return
    if (state.inPlayerSettings()) { returnToPlayer(); return }
    when (state.backStep()) {
        BackStep.Root -> Unit
        BackStep.Sources -> backSources()
        BackStep.Player -> if (state.playerSources) closePlayerSources() else closePlayer()
        BackStep.Details -> backDetails()
        BackStep.Profiles -> navigate(Screen.Profiles, record = false)
        BackStep.ManageProfiles -> stopManagingProfiles()
        BackStep.PopHistory -> popHistory()
        BackStep.Home -> navigate(Screen.Home, record = false)
        BackStep.Downloads -> navigate(Screen.Downloads, record = false)
        BackStep.ProfileSetup -> backProfileSetup()
    }
}

fun ApplicationController.navigateSystemBack() {
    if (mutable.value.screen == Screen.Sources && mutable.value.sourcesForCast) { backSources(); return }
    if (cast.state.value.expanded) { cast.collapse(); return }
    if (mutable.value.screen == Screen.Home) {
        navigate(Screen.Profiles, record = false)
        updateState { it.copy(profilesFromHome = true) }
        return
    }
    navigateBack()
}

fun ApplicationState.canNavigateBack(): Boolean =
    settingsLevelOpen() || inPlayerSettings() || backStep() != BackStep.Root

fun ApplicationState.systemBackStaysInApp(): Boolean = when (screen) {
    Screen.RecoveryCodes -> true
    Screen.Home -> true
    else -> canNavigateBack()
}

private enum class BackStep { Root, Sources, Player, Details, Profiles, ManageProfiles, PopHistory, Home, Downloads, ProfileSetup }

private fun ApplicationState.backStep(): BackStep = when (screen) {
    Screen.Sources -> BackStep.Sources
    Screen.Player -> BackStep.Player
    Screen.Details -> BackStep.Details
    Screen.Connect, Screen.RecoveryCodes -> BackStep.Root
    Screen.ProfilePin, Screen.ProfileEdit -> BackStep.Profiles
    Screen.Profiles -> when {
        profileSetup != null -> if (profileSetup.canGoBack) BackStep.ProfileSetup else BackStep.Root
        managingProfiles -> BackStep.ManageProfiles
        profilesFromHome -> BackStep.Root
        offlinePicker && navBack.isNotEmpty() -> BackStep.PopHistory
        offlinePicker -> BackStep.Downloads
        selectedProfile == null -> BackStep.Root
        navBack.isNotEmpty() -> BackStep.PopHistory
        else -> BackStep.Home
    }
    else -> when {
        screen == Screen.Downloads && offline -> BackStep.Root
        navBack.isNotEmpty() -> BackStep.PopHistory
        screen == Screen.Home -> BackStep.Root
        else -> BackStep.Home
    }
}

private fun ApplicationState.settingsLevelOpen() =
    screen == Screen.Settings && (parentTitles != null || settingsPage?.parent() != null)

fun ApplicationController.showSettingsPage(page: SettingsPage) {
    if (holdsUnsavedRecoveryCode(page)) return
    if (mutable.value.screen == Screen.Settings && mutable.value.settingsPage != page)
        updateState { it.copy(settingsPage = page, settingsAddonTarget = it.settingsAddonTarget.takeIf { page.section == "Add-ons" }) }
}

fun ApplicationController.openAddonsSettings() = openSettingsSection("Add-ons")

fun ApplicationController.openSettingsSection(section: String, addonTarget: String? = null) {
    if (!mutable.value.settingsSectionListed(section)) return
    updateState { it.copy(settingsEntrySection = section, settingsAddonTarget = addonTarget, settingsPage = null) }
    navigate(Screen.Settings)
}

fun ApplicationController.configureSource(providerId: String) {
    val section = sourceSettingsSection(providerId) ?: return
    val target = providerId.takeIf { it.startsWith("addon:") }
    val state = mutable.value
    if (state.screen == Screen.Player && state.playerSources && state.playback != null)
        visitSettingsFromPlayer(section, addonTarget = target)
    else openSettingsSection(section, addonTarget = target)
}

private fun ApplicationController.backWithinSettings(): Boolean {
    val state = mutable.value
    if (state.screen == Screen.Settings && state.newRecoveryCode != null && state.settingsPage?.section == newRecoveryCodeSection) {
        leaveNewRecoveryCode(); return true
    }
    if (!state.settingsLevelOpen()) return false
    if (state.parentTitles != null) { closeParentTitles(); return true }
    val parent = state.settingsPage?.parent() ?: return false
    updateState { it.copy(settingsPage = parent) }
    return true
}

fun ApplicationController.navigateForward() {
    val state = mutable.value
    val target = state.navForward.lastOrNull() ?: return
    updateState {
        if (it.screen == Screen.Details && target.screen == Screen.Details && target.detail != null)
            it.copy(navForward = it.navForward.dropLast(1), detailHistory = it.detailVisits())
        else
            it.copy(navForward = it.navForward.dropLast(1), navBack = it.navBack + it.captureBackEntry(it.screen), detailHistory = emptyList())
    }
    restoreScreen(target)
}

internal fun ApplicationController.returnTo(screen: Screen) {
    val entry = mutable.value.navBack.lastOrNull()?.takeIf { it.screen == screen }
    updateState { current -> current.copy(navBack = if (current.navBack.lastOrNull()?.screen == screen) current.navBack.dropLast(1) else current.navBack) }
    if (entry != null) restoreScreen(entry) else navigate(screen, record = false)
}

private fun ApplicationController.popHistory() {
    val state = mutable.value
    val target = state.navBack.lastOrNull() ?: return
    updateState { it.copy(navBack = it.navBack.dropLast(1), navForward = it.navForward + it.captureBackEntry(it.screen)) }
    restoreScreen(target)
}
