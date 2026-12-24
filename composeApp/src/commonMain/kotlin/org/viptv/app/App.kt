package org.viptv.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.theme.*
import org.viptv.app.state.*
import org.viptv.app.updates.AppUpdateRequiredNotice
import org.viptv.app.updates.LocalAppUpdater
import org.viptv.app.updates.appUpdateAction
import org.viptv.app.updates.dismissUpdateRequired
import org.viptv.app.updates.updateRequiredNoticeAllowed
import org.viptv.app.connection.browserOrigin
import org.viptv.app.connection.offMainRemoteFactory
import org.viptv.app.features.entry.*
import org.viptv.app.features.home.HomeScreen
import org.viptv.app.features.home.CardActions
import org.viptv.app.features.home.LocalCardActions
import org.viptv.app.features.search.SearchScreen
import org.viptv.app.features.details.DetailsScreen
import org.viptv.app.features.details.ForgetTitlePagesExcept
import org.viptv.app.features.details.TitlePage
import org.viptv.app.features.settings.SettingsScreen
import org.viptv.app.features.settings.HouseholdPinDialog
import org.viptv.app.features.settings.TvHouseholdPinDialog
import org.viptv.app.features.settings.LocalTvDisplayState
import org.viptv.app.features.settings.rememberSystemReducedMotion
import org.viptv.app.features.settings.rememberTvDisplayState
import org.viptv.app.features.settings.reducedMotion
import org.viptv.app.features.settings.accentColor
import org.viptv.app.features.settings.showRatings
import org.viptv.app.features.settings.tvTextScale
import org.viptv.app.features.settings.fitToScreen
import org.viptv.app.features.settings.LocalWatchOnTv
import org.viptv.app.features.settings.rememberWatchOnTvAvailable
import org.viptv.app.features.settings.rememberWatchOnTvState
import org.viptv.app.features.remote.RemoteHeaderButton
import org.viptv.app.features.remote.TvRemoteOverlay
import org.viptv.app.features.sources.SourcesScreen
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.LocalPlayerSession
import org.viptv.app.features.player.LocalPlayerSessions
import org.viptv.app.features.player.PlayerRoute
import org.viptv.app.features.history.HistoryScreen
import org.viptv.app.features.browse.BrowseScreen
import org.viptv.app.features.library.LibraryScreen
import org.viptv.app.features.calendar.CalendarScreen
import org.viptv.app.features.live.LiveScreen
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.components.*
import org.viptv.engine.wire.Card

@Composable
fun App(
    television: Boolean = false,
    browser: Boolean = false,
    localDatabase: String? = null,
    desktopChrome: Boolean = false,
    desktopMenuOpen: Boolean = false,
    providedController: ApplicationController? = null,
    manageControllerLifecycle: Boolean = true,
    imageDiagnostics: ((String) -> Unit)? = null,
    entryBackChanged: ((() -> Unit)?) -> Unit = {},
    defaultServer: String = "",
    desktopFullscreen: Boolean = false,
    toggleDesktopFullscreen: () -> Unit = {},
    browserFullscreen: Boolean = false,
    toggleBrowserFullscreen: (() -> Unit)? = null,
    browserPictureInPicture: Boolean = false,
    toggleBrowserPictureInPicture: (() -> Unit)? = null,
) {
    org.viptv.app.images.ConfigureImageLoading(imageDiagnostics)
    val scope = rememberCoroutineScope()
    val controller = providedController ?: remember { ApplicationController(scope, remoteFactory = offMainRemoteFactory) }
    val playerSessions = LocalPlayerSessions.current
    val playerSession = remember(controller) { playerSessions?.invoke(controller, scope) }
    DisposableEffect(playerSession) { onDispose { playerSession?.close() } }
    val state by controller.state.collectAsState()
    val deviceLink by controller.deviceLink.collectAsState()
    val systemSearch by controller.systemSearchRequest.collectAsState()
    val heldSession by controller.heldSession.collectAsState()
    val passkeyAuthenticator = org.viptv.app.connection.LocalPasskeyAuthenticator.current
    val routes = rememberSaveableStateHolder()
    val heroShown = rememberSaveable(state.selectedProfile) { mutableStateOf<String?>(null) }
    routes.ForgetTitlePagesExcept(state.reachableTitleVisits())
    LaunchedEffect(controller, manageControllerLifecycle, localDatabase) { if (manageControllerLifecycle) controller.restore(localDatabase) }
    // A device sign-in link opens Add a device only once signed in with a profile chosen.
    LaunchedEffect(deviceLink, state.screen, state.starting) { controller.deliverDeviceCode() }
    LaunchedEffect(systemSearch, state.screen, state.starting, state.selectedProfile, state.profileToOpen, state.profileSetup,
        state.householdPinTitle) { controller.deliverSystemSearch() }
    DisposableEffect(controller, manageControllerLifecycle) { onDispose { if (manageControllerLifecycle) controller.disconnect() } }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(controller, lifecycle, manageControllerLifecycle) {
        val observer = controller.foregroundObserver()
        if (manageControllerLifecycle) lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); if (manageControllerLifecycle) controller.appForeground(false) }
    }
    val tvDisplay = rememberTvDisplayState()
    val surface = inputSurface(television, browser, desktopChrome)
    val reduceMotion = reducedMotion(tvDisplay.value, rememberSystemReducedMotion())
    val accent = accentColor(tvDisplay.value)
    val ratings = showRatings(tvDisplay.value)
    val textScale = tvTextScale(tvDisplay.value)
    val fitScreen = fitToScreen(tvDisplay.value)
    val localMode = state.localMode
    val watchOnTvState = LocalWatchOnTv.current ?: rememberWatchOnTvState()
    val watchOnTvPlatform = rememberWatchOnTvAvailable()
    var remoteOpen by remember { mutableStateOf(false) }
    val castState by controller.cast.state.collectAsState()
    val castAllowed = !television && !desktopChrome
    LaunchedEffect(controller, castAllowed) { controller.allowCast(castAllowed) }
    val castUi = remember(castState, controller, castAllowed) { if (castAllowed) org.viptv.app.cast.CastUi(castState, controller.cast, controller::castChannel) else null }
    val expandedCast = castState.session?.takeIf { castUi != null && castState.expanded }
    val castSources = state.screen == Screen.Sources && state.sourcesForCast && expandedCast != null
    LaunchedEffect(expandedCast, state.screen, state.sourcesForCast) {
        if (expandedCast == null && state.screen == Screen.Sources && state.sourcesForCast) controller.backSources()
    }
    val contentScreen = if (castSources) state.sourceReturnScreen else state.screen
    val castMini = castState.session?.takeIf { castUi != null && !castState.expanded && contentScreen != Screen.Player }
    val pendingMutation = remember(controller, state.mutations) { org.viptv.app.components.PendingMutationUi(state.mutations, controller::retryMutation) }
    val cardActions = remember(controller, localMode) {
        CardActions(play = controller::continueTitle, toggleSave = controller::toggleFavorite,
            isSaved = { controller.state.value.isSaved(it) },
            chooseSource = controller::chooseSource, playFromStart = controller::playTitleFromStart,
            markWatched = if (localMode) null else controller::toggleWatched)
    }
    val engineDownloads = controller.downloads.takeIf { !television && !browser }
    val downloadActions = remember(controller, engineDownloads) {
        engineDownloads?.let { downloads ->
            org.viptv.app.features.downloads.DownloadActions(downloads, controller::downloadTitle, controller::downloadSeason,
                controller::downloadNext, controller::downloadSeries, controller::chooseDownloadSource, controller::changeDownloadSource,
                controller::playDownload,
                openPage = { controller.navigate(Screen.Downloads) }, notice = { controller.showNotice(it) },
                detailsOpened = controller::downloadOpened, deleteSeriesDownloads = controller::deleteSeriesDownloads)
        }
    }
    val downloadIndex = downloadActions?.let { org.viptv.app.features.downloads.rememberDownloadIndex(it) } ?: emptyMap()
    val hasDownloads = downloadActions != null
    val serverDown = (hasDownloads && state.offline) || state.backendBannerShown
    val changesServer = !browser && !localMode
    val offlineStatus = remember(controller, state.offlineCause, state.offlineRetrying, hasDownloads, changesServer) {
        org.viptv.app.components.OfflineStatus(state.offlineCause, state.offlineRetrying, controller::retryConnection, downloads = hasDownloads,
            changeServer = controller::changeServer.takeIf { changesServer && state.offlineCause == OfflineCause.ServerUnreachable })
    }
    val kept = remember(controller, heldSession, hasDownloads, television) {
        heldSession?.let { ServerReturn(it.server, hasDownloads, television, controller::returnToServer) }
    }
    val offlineSession = hasDownloads && state.offlineSession
    val offlinePage = offlineSession && state.offlinePage
    val offlineBanner = serverDown && !television && !offlinePage && offlineBannerScreen(state.screen)
    val tvBanner = serverDown && television && backendBannerScreen(state.screen)
    val belowPage = offlineStatus.changeServer.takeIf { serverDown && state.screen in setOf(Screen.ProfilePin, Screen.ProfileEdit) }
    val tvWayOut = tvBanner || television && belowPage != null
    val notice = state.notice?.takeIf { backendBannerScreen(state.screen) }
    val bannerFocus = remember { TvBannerFocus() }
    val noticeSpace = rememberNoticeSpace()
    val screenCovers = rememberScreenCovers()
    val tvTabFocus = remember { org.viptv.app.components.TvTabFocus() }.also { it.backChanged = entryBackChanged }
    val noticeFocus = remember { TvNoticeFocus() }
    val focusManager = LocalFocusManager.current
    var appHasFocus by remember { mutableStateOf(false) }
    val corner = LocalTvCorner.current
    val focusLost = { !appHasFocus && corner?.focused == null }
    val aboveHeader = {
        when {
            tvBanner -> bannerFocus.requester.requestPlacedFocus()
            notice?.action != null -> noticeFocus.requester.requestPlacedFocus()
            else -> false
        }
    }
    if (corner != null) SideEffect {
        corner.page = TvCornerPage(
            above = { tvTabFocus.tab.requestPlacedFocus() || aboveHeader() },
            below = { tvTabFocus.enterPage() || focusManager.moveFocus(FocusDirection.Down) },
            resume = {
                if (!appHasFocus && !tvTabFocus.enterPage()) {
                    tvTabFocus.tab.requestPlacedFocus()
                    focusManager.moveFocus(FocusDirection.Down)
                }
            })
    }
    var bannerHadFocus by remember { mutableStateOf(false) }
    var noticeHadFocus by remember { mutableStateOf(false) }
    LaunchedEffect(tvWayOut) {
        if (tvWayOut) {
            snapshotFlow { bannerFocus.focused.value }.collect { if (it) bannerHadFocus = true }
            return@LaunchedEffect
        }
        if (!bannerHadFocus) return@LaunchedEffect
        bannerHadFocus = false
        // The banner's Retry leaves composition while it holds focus, so Compose clears focus with it: put the D-pad back on the page.
        repeat(2) { withFrameNanos { } }
        if (focusLost()) focusManager.moveFocus(FocusDirection.Down)
    }
    // The notice's Undo leaves the same way when it is pressed or expires while the D-pad is on it.
    LaunchedEffect(notice?.serial) {
        if (notice != null) {
            snapshotFlow { noticeFocus.focused.value }.collect { if (it) noticeHadFocus = true }
            return@LaunchedEffect
        }
        if (!noticeHadFocus) return@LaunchedEffect
        noticeHadFocus = false
        repeat(2) { withFrameNanos { } }
        if (focusLost()) focusManager.moveFocus(FocusDirection.Down)
    }
    val detailKey = state.detail?.item?.let { org.viptv.app.connection.cardLookupKey(it) }
    LaunchedEffect(detailKey) { controller.loadEpisodeFiller() }
    val episodeFiller = remember(state.detail, state.episodeFiller) { EpisodeFillerLabels.of(state.detail, state.episodeFiller) }
    CompositionLocalProvider(LocalTvDisplayState provides tvDisplay, LocalReducedMotion provides reduceMotion,
        LocalAccent provides accent, LocalShowRatings provides ratings,
        LocalTvTextScale provides textScale, LocalFitToScreen provides fitScreen,
        LocalCardActions provides cardActions, LocalWatchOnTv provides watchOnTvState,
        org.viptv.app.cast.LocalCast provides castUi,
        LocalPendingAction provides state.pendingAction,
        org.viptv.app.components.LocalPendingMutation provides pendingMutation,
        org.viptv.app.features.details.LocalEpisodeFiller provides episodeFiller,
        org.viptv.app.features.details.LocalDetailSeasonPicked provides controller::detailSeasonPicked,
        org.viptv.app.features.downloads.LocalDownloadActions provides downloadActions,
        org.viptv.app.features.downloads.LocalDownloadIndex provides downloadIndex,
        LocalPlayerSession provides playerSession,
        LocalDownloadsShown provides (downloadActions != null),
        LocalNoticeSpace provides noticeSpace,
        LocalScreenCovers provides screenCovers) {
    org.viptv.app.components.UserInputRoot(controller::viewerInput) {
    ViptvTheme(television, pointer = browser || desktopChrome, activationKeys = surface.bindsActivationKeys) {
        ScreenRoot(television, surface == InputSurface.Touch, fullBleed = playerDrawsEdgeToEdge(contentScreen, television), modifier = Modifier.fillMaxSize()
            // Observed, never consumed: an aged Home waits until the viewer stops interacting.
            .onPreviewKeyEvent { controller.userActivity(); false }
            // The crash card, the banner and the notice take no focus: Up from a page's topmost control is how the
            // D-pad reaches Send report, Retry and Undo, with or without a header rail.
            .onKeyEvent { event ->
                if (!television || event.type != KeyEventType.KeyDown || event.key != Key.DirectionUp) false
                else if (corner?.besidePage == null && !tvBanner && notice?.action == null) false
                else focusManager.moveFocus(FocusDirection.Up) ||
                    !bannerFocus.focused.value && (!tvTabFocus.headerFocused && corner?.enter() == true || aboveHeader())
            }
            .onFocusChanged { appHasFocus = it.hasFocus }
            .pointerInput(controller) { awaitPointerEventScope { observeViewerInput(controller::userActivity) } }
            .background(if (browser && contentScreen == Screen.Player) androidx.compose.ui.graphics.Color.Transparent else Palette.background)) {
            val unreachable = startupUnreachable(state, browser)
            if (state.starting || unreachable) {
                val reason = state.error?.takeIf { unreachable && !state.starting }
                val retry = controller::retryStartup.takeIf { reason != null && !state.busy }
                val leave: () -> Unit = if (browser) controller::disconnect else controller::changeServer
                DisposableEffect(controller, browser) { entryBackChanged(leave.takeIf { browser }); onDispose { entryBackChanged(null) } }
                if (television) TvSplash(leave, reason, retry)
                else StartupScreen(leave, reason, retry, label = if (browser) "Change connection" else CHANGE_SERVER)
                return@ScreenRoot
            }
            val compact = maxWidth < 640.dp && !television
            val touch = surface == InputSurface.Touch
            val tablet = !compact && touch
            val phone = compact || phoneShell(maxWidth, maxHeight, television, touch)
            val barFades = barsFadeContent(television, desktopChrome, browser, touch, maxWidth)
            val bottomBar = bottomBarShown(contentScreen, compact, browser, desktopChrome)
            val keyboard = keyboardShown()
            val phoneScroll = remember { PhoneScroll() }
            val barShown = bottomBar && !keyboard
            val density = LocalDensity.current
            SideEffect { with(density) { phoneScroll.thresholdsPx(PhoneBarHide.toPx(), PhoneBarReveal.toPx()) } }
            LaunchedEffect(state.screen, phoneScroll) { phoneScroll.reset() }
            val barHeight = if (bottomBar) bottomBarClearance() else 0.dp
            val barSlide = bottomBarSlide(hidden = phoneScroll.barHidden || keyboard)
            val windowShort = maxHeight < org.viptv.app.components.TabletMinSide
            val castMiniOverlay = castMini != null && !browser && !tablet
            val castMiniDocked = castMini != null && tablet
            val barFade = if (castMiniOverlay) 0.dp else ScrollEdgeFadeHeight
            val bottomInset = LocalBottomInset.current
            val castMiniReserve = if (castMiniOverlay && castMini != null) org.viptv.app.cast.castMiniHeight(castMini, maxWidth) else 0.dp
            val castMiniBase = Modifier.background(Palette.raised).padding(bottom = bottomInset)
            val bottomClearance = if (castMiniDocked) 0.dp
                else (if (barShown) barHeight else 0.dp) + bottomInset + castMiniReserve
            val animeAvailable = state.animeAvailable
            val showsGenreChip = touch && contentScreen == Screen.Home
            LaunchedEffect(showsGenreChip, state.selectedProfile, state.home?.scope, state.home?.revision) { if (showsGenreChip) controller.loadHomeGenres() }
            val homeGenres = remember(controller, state.homeGenres, showsGenreChip, state.selectedProfile) {
                state.homeGenres?.takeIf { showsGenreChip && it.profile == state.selectedProfile }?.let { HomeGenrePicker(it.choices, controller::browseGenre) }
            }
            // A full Continue Watching row reads the whole list once per Home revision to know whether it ends with "See all".
            val continueRowSize = state.home?.rows?.find { it.id == org.viptv.app.features.home.CONTINUE_ROW }?.cards?.size
            LaunchedEffect(state.selectedProfile, state.home?.scope, state.home?.revision, continueRowSize) { controller.checkContinueWatching() }
            val navigationScreen = if (contentScreen == Screen.ContinueWatching) Screen.Library else contentScreen
            BehindCovers(screenCovers, television) {
            when (contentScreen) {
                Screen.Connect -> ConnectScreen(browser, browserOrigin() ?: defaultServer.takeUnless { it.trimEnd('/') == heldSession?.server?.origin?.trimEnd('/') }.orEmpty(), state.busy, state.error,
                    localDatabase?.takeUnless { heldSession?.server?.restricted == true }?.let { { controller.useLocal(it) } }, controller::connect, desktopChrome, compact && !television && !browser && !desktopChrome, television, entryBackChanged,
                    pairing = state.devicePairing, startPairing = controller::startDevicePairing, cancelPairing = controller::cancelDevicePairing,
                    register = if (browser) ({ username, name, password -> controller.registerAccount(browserOrigin().orEmpty(), username, name, password) }) else null,
                    registerNative = if (state.registrationEnabled) controller::registerAccount else null,
                    registrationEnabled = state.registrationEnabled,
                    recover = if (browser) ({ username, code, password -> controller.recoverAccount(browserOrigin().orEmpty(), username, code, password) }) else null,
                    retry = if (state.startupRetryable) controller::retryStartup else null,
                    errorCode = state.errorCode,
                    passkeys = passkeyAuthenticator.takeIf { browser && it.available }?.let { authenticator ->
                        val passkeyOrigin = browserOrigin().orEmpty()
                        PasskeySignInActions(
                            signIn = { controller.connectWithPasskey(passkeyOrigin, authenticator) },
                            offerAutofill = { controller.offerPasskeyAutofill(passkeyOrigin, authenticator) },
                            stopAutofill = { controller.stopPasskeyAutofill(authenticator) })
                    },
                    nativePasskey = passkeyAuthenticator.takeIf { !browser && !television && it.available }?.let { authenticator ->
                        NativePasskeySignIn(state.busy && state.passkeySignIn) { controller.connectWithPasskey(it, authenticator) } },
                    code = state.signInCode?.let { code -> org.viptv.app.features.entry.SignInCodeChallenge(code.username, state.busy,
                        code.error, code.attempt, controller::verifySignInCode, controller::cancelSignInCode) },
                    kept = kept)
                Screen.RecoveryCodes -> {
                    val sessionOver = browser || state.error == SIGN_IN_AGAIN
                    RecoveryCodesScreen(state.recoveryKit, state.busy, state.error, controller::finishAccountEntry,
                        if (sessionOver) controller::disconnect else controller::changeServer, television = television,
                        server = controller.connection?.origin, signInLabel = if (sessionOver) "Return to sign in" else CHANGE_SERVER)
                }
                Screen.Profiles -> Box(Modifier.fillMaxSize()) {
                    val setup = state.profileSetup
                    if (setup != null) {
                        val target = profileMutationTarget(PROFILE_SETUP)
                        val leaves = changesServer && setup.purpose == ProfileSetupPurpose.FirstProfile
                        val actions = remember(controller, leaves) { ProfileSetupActions(controller::nameProfileSetup,
                            { controller.pickProfileSetupAvatar(it.style, it.choice) }, { controller.finishProfileSetup() },
                            { controller.finishProfileSetup(skip = true) }, controller::backProfileSetup,
                            controller::changeServer.takeIf { leaves }) }
                        ProfileSetupScreen(setup, state.mutations.isPending(target), state.mutations.failure(target) ?: state.error,
                            if (television) AvatarPickerLayout.Television else if (compact) AvatarPickerLayout.Phone else AvatarPickerLayout.Desktop, actions,
                            backChanged = entryBackChanged)
                        return@Box
                    }
                    ProfilesScreen(state.pickerProfiles, state.busy, state.error, state.localMode || state.profileManagement?.canManage == true, state.managingProfiles, compact, desktopChrome,
                        controller::selectProfile, controller::editProfile, controller::manageProfiles, controller::stopManagingProfiles, controller::createProfile, television,
                        // The picker opened by Back from Home has no arrow: Back leaves the app.
                        back = if ((state.selectedProfile != null || state.offlinePicker) && !state.profilesFromHome) controller::navigateBack else null,
                        offline = state.offlinePicker, current = state.currentProfile?.id, addProfile = controller::beginAddProfile,
                        askOwner = !state.localMode && state.profileManagement?.capabilities?.create?.let { it.availability != "Available" } == true,
                        changeServer = controller::changeServer.takeIf { changesServer && state.selectedProfile == null })
                }
                Screen.ProfilePin -> AboveChangeServer(belowPage, television, bannerFocus) { ProfilePinScreen(state.profiles.find { it.id == (state.leavePinFrom ?: state.profileToOpen) }, compact,
                    state.busy, state.error, controller::submitProfilePin, controller::navigateBack, television,
                    leaving = state.leavePinFrom != null) }
                Screen.ProfileEdit -> AboveChangeServer(belowPage, television, bannerFocus) { ProfileEditScreen(state.profiles.find { it.id == state.profileToEdit }, state.profiles.size,
                    state.busy, state.profileEditFailure ?: state.error, compact, controller::navigateBack, controller::renameProfile,
                    controller::setProfilePin, controller::setProfileAvatar, controller::deleteProfile, television, entryBackChanged, pinAvailable = state.localMode,
                    editingCurrent = state.profileToEdit == state.selectedProfile, openSettings = controller::profileSettings,
                    language = state.preferences?.takeIf { state.profileToEdit == state.selectedProfile }?.preferences?.let { it.preferred_audio_language ?: "Original audio" },
                    maturity = state.profileManagement?.profiles?.find { it.id == state.profileToEdit }?.let { if(it.kids)it.max_age?.let { age -> "Up to age $age" } ?: "Kids restrictions" else "No profile restriction" }) }
                Screen.Player -> PlayerRoute(state, controller, television, !browser && !television && !desktopChrome, browser, entryBackChanged,
                    fullscreen = if (desktopChrome) desktopFullscreen else browser && browserFullscreen,
                    toggleFullscreen = when {
                        desktopChrome -> toggleDesktopFullscreen
                        browser -> toggleBrowserFullscreen
                        else -> null
                    },
                    pictureInPicture = browser && browserPictureInPicture,
                    togglePictureInPicture = if (browser) toggleBrowserPictureInPicture else null)
                else -> org.viptv.app.components.BelowTvBanner(tvBanner, offlineStatus, bannerFocus, Modifier.docks(noticeSpace, DockEdge.Top),
                    enter = { !tvTabFocus.headerFocused && corner?.enter() == true },
                    leave = { tvTabFocus.tab.requestPlacedFocus() || corner?.enter() == true || tvTabFocus.enterPage() }) {
                  val prefs = watchOnTvState.value
                  val remoteTvName = watchOnTvState.selected?.name
                  val remote: (@Composable () -> Unit)? =
                      if (watchOnTvPlatform && remoteTvName != null) {
                          { RemoteHeaderButton(remoteTvName, showTip = !prefs.tipDismissed, dismissTip = watchOnTvState::dismissRemoteTip, open = { remoteOpen = true }) }
                      } else null
                  CompositionLocalProvider(LocalHomeGenres provides homeGenres, LocalNextEpisodes provides state.continueNext,
                      LocalBarsFadeContent provides barFades, LocalBottomBarFades provides (barShown && !castMiniOverlay),
                      LocalBottomClearance provides bottomClearance, LocalAnimeAvailable provides animeAvailable,
                      LocalHeaderRemote provides remote, LocalPhoneScroll provides phoneScroll, LocalHeaderPills provides phone,
                      LocalTvBannerFocus provides bannerFocus.takeIf { tvBanner },
                      org.viptv.app.components.LocalTvTabFocus provides tvTabFocus.takeIf { television }) { Column(Modifier.fillMaxSize()) {
                    if (browser || (television && contentScreen !in listOf(Screen.Home, Screen.Details, Screen.Sources, Screen.Settings))) TopNavigation(navigationScreen, television, controller::navigate, state.currentProfile)
                    else if (!desktopChrome && !browser && !television && contentScreen !in listOf(Screen.Details, Screen.Sources, Screen.History, Screen.Search, Screen.Settings)) {
                        if (phone) PhoneHeader(navigationScreen, state.currentProfile, controller::navigate)
                        else if (tablet) TabletHeader(navigationScreen)
                    }

                    Row(Modifier.weight(1f)) {
                        Box(Modifier.docks(noticeSpace, DockEdge.Start)) {
                        if (tablet && contentScreen !in listOf(Screen.Details, Screen.Sources)) TabletNavigation(navigationScreen, state.currentProfile, controller::navigate)
                        else if (desktopChrome && (!compact || desktopMenuOpen)) SideNavigation(
                            when (contentScreen) {
                                Screen.Details -> navHighlightPage(state.detailReturnScreen)
                                Screen.Sources -> navHighlightPage(if (state.sourceReturnScreen == Screen.Details) state.detailReturnScreen else state.sourceReturnScreen)
                                else -> navigationScreen
                            },
                            openAddons = controller::openAddonsSettings,
                            profile = state.currentProfile,
                            navigate = controller::navigate)
                        }
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                        if (offlineBanner) Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
                            org.viptv.app.components.OfflineBanner(offlineStatus, if (hasDownloads) ({ controller.navigate(Screen.Downloads) }) else null,
                                Modifier.docks(noticeSpace, DockEdge.Top), short = windowShort)
                        }
                        PullRefresh(touch, enabled = contentScreen in PULL_REFRESH_SCREENS,
                            refresh = controller::pullToRefresh, modifier = Modifier.weight(1f).fillMaxWidth()) {
                        val pageArea: @Composable (Screen) -> Unit = { current ->
                        if (offlineSession && offlinePageScreen(current)) org.viptv.app.components.OfflinePage(offlineStatus,
                            org.viptv.app.components.pageStateLayout(television, compact), { controller.navigate(Screen.Downloads) })
                        else when (current) {
                            Screen.Home -> {
                                // The hero rotates while the viewer is present, so an idle window draws nothing; TV keeps its own timer.
                                if (!television) LaunchedEffect(controller) { controller.trackViewerPresence() }
                                val viewerPresent = controller.viewerPresent
                                val homeContent: @Composable () -> Unit = { HomeScreen(state.home, television, controller::open, controller::refresh, desktopChrome, busy = state.busy, error = state.error,
                                play = controller::continueTitle, tablet = tablet, navigate = controller::navigate, browser = browser, profile = state.currentProfile, backChanged = entryBackChanged, save = controller::toggleFavorite, saved = { card -> state.isSaved(card) },
                                summaryCards = state.summaryCards, enrichSummary = controller::enrichSummary, heroRotates = viewerPresent, heroCovered = contentScreen != Screen.Home, heroShown = heroShown,
                                seeAllFor = { state.rowSeeAll(it) }, openSeeAll = { list ->
                                    if (list.browse != null) routes.removeState(browsePageKey(state.selectedProfile, list.screen))
                                    controller.navigate(list.screen, browse = list.browse)
                                },
                                moreRow = controller::homeRowPage, rowBusy = state.homeRowBusy, rowErrors = state.homeRowErrors,
                                removeContinueWatching = if (state.localMode) null else controller::removeFromContinueWatching) }
                                // Kept per profile on every layout, so Back finds the row and focus it left.
                                routes.SaveableStateProvider("${state.selectedProfile}:home", homeContent)
                            }
                            Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime ->
                                routes.SaveableStateProvider(browsePageKey(state.selectedProfile, current)) {
                                    if (browser) org.viptv.app.features.browse.BrowserBrowseRoute(state, controller)
                                    else BrowseScreen(current, state.home, television, controller::open, state.browseCards, state.browseControls, state.browseQuery, state.busy, state.error, controller::browseFilter, if (state.browseNext != null) controller::browseMore else null,
                                        multipleChanged = controller::browseSelections, browser = browser, applyQuery = controller::applyBrowse, retry = controller::retryBrowse, pageError = state.browsePageError,
                                        failures = state.browseFailures, manageAddons = controller::openAddonsSettings)
                                }
                            Screen.Search -> routes.SaveableStateProvider("${state.selectedProfile}:search") {
                                SearchScreen(state.searchTerm, state.results, state.addons, state.busy, state.error, desktopChrome,
                                    controller::search, controller::openSearchResult, television, controller::editSearch, searchRows = state.searchRows,
                                    filters = state.searchFilters, filterChanged = controller::searchFilters,
                                    focusResults = state.searchFocusResults, retry = controller::retrySearch,
                                    recentSearches = state.recentSearches, trendingSearches = state.trendingSearches,
                                    clearRecents = controller::clearRecentSearches, submit = controller::submitSearch,
                                    browser = browser, tablet = tablet, systemSearch = state.systemSearch)
                            }
                            // The details page stays composed under the sources sheet, so nothing reloads or flashes behind it.
                            Screen.Details, Screen.Sources -> routes.TitlePage(state.titleVisit) {
                                DetailsAndSources(current, state, controller, television, tablet, browser = false)
                            }
                            Screen.Calendar -> routes.SaveableStateProvider("${state.selectedProfile}:calendar") {
                                CalendarScreen(state.calendarDays, state.calendarEntries, television, controller::open, { controller.navigate(Screen.Settings) }, available = !state.localMode && state.calendarAvailable, busy = state.busy, error = state.error,
                                    type = state.calendarType, week = state.calendarWeek, filter = state.calendarFilter, filterChanged = controller::calendarFilter, controls = true, categoryChanged = controller::calendarCategory, weekChanged = controller::calendarWeek, watch = controller::watchCalendar,
                                    sources = state.calendarSources, openEntry = controller::openCalendarEntry, browser = browser, retry = controller::retryCalendar,
                                    dayChanged = controller::rolloverCalendar, month = state.calendarMonth, monthLabel = state.calendarMonthLabel,
                                    monthChanged = if (state.calendarUseWeek) null else controller::calendarMonth)
                            }
                            Screen.Live -> routes.SaveableStateProvider("${state.selectedProfile}:live") {
                                org.viptv.app.features.live.LiveRoute(state, controller, television)
                            }
                            Screen.Library -> routes.SaveableStateProvider("${state.selectedProfile}:library") {
                                org.viptv.app.features.library.LibraryRoute(state, controller, television)
                            }
                            Screen.Downloads -> routes.SaveableStateProvider("${state.selectedProfile}:downloads") {
                                downloadActions?.let { actions ->
                                    org.viptv.app.features.downloads.DownloadsScreen(actions, state.offline, { controller.navigate(Screen.Home) }, showTitle = !phone,
                                        status = offlineStatus, preferences = state.preferences?.preferences)
                                }
                            }
                            Screen.ContinueWatching -> routes.SaveableStateProvider("${state.selectedProfile}:continue") {
                                org.viptv.app.features.continuewatching.ContinueWatchingRoute(state, controller, television)
                            }
                            Screen.History -> routes.SaveableStateProvider("${state.selectedProfile}:history") {
                                if (television) org.viptv.app.features.history.TvHistoryScreen(state.history, state.busy, state.error,
                                    controller::open, controller::clearHistory, { controller.navigate(Screen.Home) },
                                    correct = controller::correctHistory, localMode = state.localMode, retry = controller::retryHistory)
                                else HistoryScreen(state.history, state.busy, state.error, controller::open, controller::clearHistory, controller::navigateBack,
                                    correct = controller::correctHistory, localMode = state.localMode, retry = controller::retryHistory)
                            }
                            Screen.Settings -> org.viptv.app.features.settings.SettingsRoute(state, controller, browser, television, compact, desktop = desktopChrome,
                                entryBackChanged = entryBackChanged)
                            else -> Column(Modifier.padding(32.dp)) { Text(current.name, style = MaterialTheme.typography.headlineLarge) }
                        }
                        }
                        val overlaySourcesOverBackdrop = contentScreen == Screen.Sources && state.sourceReturnScreen != Screen.Details
                        if (television) {
                            Box(Modifier.fillMaxSize()) {
                                pageArea(if (overlaySourcesOverBackdrop) detailBackdrop(state.sourceReturnScreen) else contentScreen)
                                if (overlaySourcesOverBackdrop)
                                    DetailsAndSources(contentScreen, state, controller, television, tablet, browser = false)
                            }
                        } else {
                            val page = when {
                                overlaySourcesOverBackdrop ->
                                    detailBackdrop(state.sourceReturnScreen)
                                browser && (contentScreen == Screen.Details || contentScreen == Screen.Sources) ->
                                    detailBackdrop(state.detailReturnScreen)
                                contentScreen == Screen.Sources -> Screen.Details
                                else -> contentScreen
                            }
                            val enter: FiniteAnimationSpec<Float> = motionSpec(tween<Float>(Motion.arrive, easing = Motion.standard))
                            val exit: FiniteAnimationSpec<Float> = motionSpec(tween<Float>(Motion.response, easing = Motion.standard))
                            AnimatedContent(
                                targetState = page,
                                transitionSpec = {
                                    ContentTransform(fadeIn(enter), fadeOut(exit), sizeTransform = null)
                                },
                                label = "page area",
                            ) { current -> pageArea(current) }
                            if ((browser && expandedCast == null && (contentScreen == Screen.Details || contentScreen == Screen.Sources)) || overlaySourcesOverBackdrop)
                                DetailsAndSources(contentScreen, state, controller, television, tablet, browser = browser,
                                    browserPage = { page -> routes.TitlePage(state.titleVisit, page) })
                        }
                        }
                        if (tablet && castMini != null) org.viptv.app.cast.CastMiniController(castMini, controller.cast,
                            Modifier.docks(noticeSpace, DockEdge.Bottom).then(castMiniBase))
                        }
                    }
                    if (browser && castMini != null) org.viptv.app.cast.CastMiniController(castMini, controller.cast, Modifier.docks(noticeSpace, DockEdge.Bottom))
                  } }
                  if (castMiniOverlay && castMini != null) Box(Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(bottom = barHeight)
                      .offset { androidx.compose.ui.unit.IntOffset(0, slidBy(barSlide.value, barHeight.toPx())) }) {
                      org.viptv.app.cast.CastMiniController(castMini, controller.cast, Modifier.docks(noticeSpace, DockEdge.Bottom).then(castMiniBase))
                  }
                  if (bottomBar) Box(Modifier.align(androidx.compose.ui.Alignment.BottomCenter)
                      .docks(noticeSpace, DockEdge.Bottom, fade = barFade)) {
                      PhoneBottomBar(navigationScreen, controller::navigate, barSlide, fade = barFade)
                  }
                  notice?.let { shown ->
                      NoticeToast(shown, television, bottomBar, undo = controller::undoRemoval,
                          dismiss = controller::dismissNotice, focus = noticeFocus.takeIf { television })
                  }
                }
            }
            }
            if (expandedCast != null) org.viptv.app.cast.CastExpandedController(expandedCast, controller.cast, controller::castChannel, castState.onTvChannel)
            var castSourceDrawerOpen by remember { mutableStateOf(false) }
            if (castSources) castSourceDrawerOpen = true
            else if (expandedCast == null) castSourceDrawerOpen = false
            if (castSources || castSourceDrawerOpen) {
                val sourceDetail = state.sourceTitle?.let { title -> state.detail?.takeIf { it.ownsCard(title) } }
                val drawer = @Composable {
                    SourcesScreen(
                        state.sourceTitle, state.sources, state.busy && !state.findingSources, state.error,
                        controller::playSource, controller::backSources, sourceDetail, television = false, tablet = tablet,
                        loadingMore = state.findingSources,
                        selectedSource = expandedCast?.target?.source?.sourceListKey() ?: state.playingSource?.sourceListKey(),
                        torrentOnlyProviders = state.torrentOnlySources, openingStage = state.openingStage,
                        groups = state.sourceGroups, drawerVisible = castSources,
                        onClosed = { castSourceDrawerOpen = false }, scrolled = controller::markSourcesScrolled,
                        errorCode = state.errorCode, openGateways = controller::openGatewaysSettings,
                        producers = state.sourceProducers, banner = state.sourcesBanner(),
                        failed = state.failedSources(), opening = state.openingSource != null,
                        retry = controller::retrySources, manageAddons = controller::openAddonsSettings,
                        configureSource = controller::configureSource, openFailure = state.openFailure,
                        downloadedSources = emptyMap(),
                    )
                }
                if (browser) org.viptv.app.features.sources.BrowserSourceDrawer(controller::backSources, drawer = drawer) else drawer()
            }
            castState.notice?.takeIf { castUi != null }?.let { text ->
                org.viptv.app.cast.CastNoticeToast(text, Modifier.noticePlace(noticeSpace, NoticeLayer.Cast, DockEdge.Top, margin = 24.dp,
                    inset = LocalBottomInset.current, shrinks = true))
            }
            val remoteTv = watchOnTvState.pairedTv()
            if (remoteOpen && remoteTv != null && !television && !browser && !desktopChrome) {
                TvRemoteOverlay(
                    tv = remoteTv,
                    devices = watchOnTvState.devices,
                    receiverUrl = controller.connection?.accountDashboardUrl?.trimEnd('/')?.let { "$it/tv/?platform=vizio" } ?: "",
                    swipeMode = watchOnTvState.value.remoteSwipe,
                    onSwipeModeChange = watchOnTvState::setRemoteSwipe,
                    scope = scope,
                    onClose = { remoteOpen = false },
                    onPairAgain = { chosen ->
                        remoteOpen = false
                        watchOnTvState.beginRepair(chosen)
                        controller.navigate(Screen.Settings)
                        controller.showSettingsPage(SettingsPage("Watch on TV"))
                    },
                    onSelectDevice = { chosen -> watchOnTvState.select(chosen.origin) },
                    onForgetDevice = { chosen ->
                        watchOnTvState.remove(chosen.origin)
                        if (watchOnTvState.devices.isEmpty()) remoteOpen = false
                    },
                    onAddDevice = {
                        remoteOpen = false
                        watchOnTvState.beginAdd()
                        controller.navigate(Screen.Settings)
                        controller.showSettingsPage(SettingsPage("Watch on TV"))
                    },
                    onUpdateDevice = watchOnTvState::update,
                    onMoveDevice = { from, to -> watchOnTvState.move(from.origin, to) },
                )
            }
            if (state.findingSources && state.screen != Screen.Sources && state.screen != Screen.Player && state.playback == null && state.sourceTitle?.direct_play != true) {
                state.sourceTitle?.let { card -> org.viptv.app.features.sources.SourceReuseNotice(card, controller::showMatchingSources) }
            }
            if (state.pendingCrashReport != null && showsCrashNotice(state.screen)) {
                CrashReportNotice(television, controller::submitCrashReport, controller::discardCrashReport)
            }
            if (state.updateRequired && controller.updateRequiredNoticeAllowed()) {
                val update = appUpdateAction(LocalAppUpdater.current)
                AppUpdateRequiredNotice(television, update?.let { act -> { controller.dismissUpdateRequired(); act() } },
                    controller::dismissUpdateRequired)
            }
            state.householdPinTitle?.let { title ->
                if (television) BoxWithConstraints(Modifier.fillMaxSize()) {
                    TvHouseholdPinDialog(title, state.busy, state.error, controller::cancelHouseholdPin,
                        controller::submitHouseholdPin, scale = maxWidth / 1920.dp)
                } else HouseholdPinDialog(title, state.busy, state.error, controller::cancelHouseholdPin,
                    controller::submitHouseholdPin)
            }
        }
    } }
    }
}

private fun browsePageKey(profile: String?, page: Screen) = "$profile:browse:${page.name}"

private val BOTTOM_BAR_HIDDEN = setOf(Screen.Details, Screen.Sources, Screen.Settings)

internal fun bottomBarShown(screen: Screen, compact: Boolean, browser: Boolean, desktopChrome: Boolean): Boolean =
    compact && !browser && !desktopChrome && screen !in BOTTOM_BAR_HIDDEN

private fun navHighlightPage(detailReturnScreen: Screen): Screen =
    if (detailReturnScreen == Screen.ContinueWatching) Screen.Library else detailReturnScreen

private val DETAIL_BACKDROP_PAGES = setOf(
    Screen.Home, Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime, Screen.Search,
    Screen.Calendar, Screen.Live, Screen.Library, Screen.ContinueWatching, Screen.History, Screen.Settings, Screen.Downloads)

internal fun offlineBannerScreen(screen: Screen): Boolean = backendBannerScreen(screen) && screen != Screen.Downloads

internal fun startupUnreachable(state: ApplicationState, browser: Boolean): Boolean =
    !browser && state.screen == Screen.Connect && state.startupRetryable && state.error != null

// Details, Sources and Player are not pages, so a backdrop without a real page behind it falls back to Home.
private fun detailBackdrop(detailReturnScreen: Screen): Screen =
    if (detailReturnScreen in DETAIL_BACKDROP_PAGES) detailReturnScreen else Screen.Home

@Composable
private fun DetailsAndSources(current: Screen, state: ApplicationState, controller: ApplicationController, television: Boolean, tablet: Boolean, browser: Boolean,
    browserPage: @Composable (@Composable () -> Unit) -> Unit = { page -> page() }) {
    Box(Modifier.fillMaxSize()) {
        val showingSources = !state.sourcesForCast && (current == Screen.Sources || state.screen == Screen.Sources)
        // The drawer stays composed one exit after Back, so Details never fades or reloads behind it.
        var sourceDrawerOpen by remember { mutableStateOf(false) }
        if (showingSources) sourceDrawerOpen = true
        val drawerShown = if (television) showingSources else showingSources || sourceDrawerOpen
        val detailsUnderDrawer = remember(showingSources, state.sourceReturnScreen) { !showingSources || state.sourceReturnScreen == Screen.Details }
        if (detailsUnderDrawer) DetailsScreen(state.detail, state.detailsBusy(),
            // A failed first load lands in state.error, which the page must show instead of drawing blank.
            (if (state.detail == null || state.detailShell) state.detailFailure else null) ?: state.error.takeIf { state.detail == null || state.detailShell },
            // Under the drawer, the dialog's own Escape and dismissal close only the drawer.
            if (browser && showingSources) controller::backSources else controller::backDetails,
            controller::playTitle, television, tablet, browser, save = controller::toggleFavorite, saved = state.isSaved(state.detail?.item), open = controller::open, loadPage = controller::detailPage, playFromStart = controller::playTitleFromStart,
            chooseSource = controller::chooseSource,
            // A Calendar row's episode comes first: Details opened from it land on its season.
            continuing = state.titleContinuing(),
            paging = state.screen == Screen.Details,
            // Back from a play tap's selector lands episodes on what is being continued; its failed read is the tap's own.
            playTap = state.playTapTitle != null,
            retry = if ((state.playTapTitle != null && state.detail == null || state.detailShell) && state.detailRetryable) controller::retryDetails else null,
            pageError = state.detailPageError,
            retryPage = if (state.detailPageError != null) controller::retryDetailPage else null,
            // The drawer over the page owns the keyboard: the dialog must not take its focus.
            closeFocusOnOpen = !(browser && showingSources),
            focus = state.detailFocus,
            sourcePreview = state.detailSourcePreview,
            previewSources = controller::previewDetailSources,
            cancelSourcesPreview = controller::releaseDetailSourcePreview,
            manageAddons = controller::openAddonsSettings,
            failures = state.detailFailures,
            browserPage = browserPage)
        if (drawerShown) {
            val downloads = org.viptv.app.features.downloads.LocalDownloadActions.current
            val forDownload = state.sourcesForDownload
            LaunchedEffect(forDownload) { if (!forDownload) downloads?.pickerClosed() }
            val choose = { source: org.viptv.engine.wire.SourceCandidate ->
                if (forDownload) downloads?.sourcePicked(source)
                controller.playSource(source)
            }
            val downloaded = remember(state.downloadedSources, state.downloads) { state.downloadedSourceItems() }
            val drawer = @Composable { SourcesScreen(state.sourceTitle, state.sources, state.busy && !state.findingSources, state.error, choose, controller::backSources, state.detail, television, tablet, loadingMore = state.findingSources, selectedSource = state.playingSource?.sourceListKey(), torrentOnlyProviders = state.torrentOnlySources, openingStage = state.openingStage, groups = state.sourceGroups, drawerVisible = showingSources, onClosed = { sourceDrawerOpen = false }, scrolled = controller::markSourcesScrolled, errorCode = state.errorCode, openGateways = controller::openGatewaysSettings, producers = state.sourceProducers, banner = state.sourcesBanner(), failed = state.failedSources(), opening = state.openingSource != null, retry = controller::retrySources, manageAddons = controller::openAddonsSettings, configureSource = controller::configureSource,
                forDownload = state.sourcesForDownload, blockedSources = state.downloadableSources, downloadedSources = downloaded,
                openFailure = state.openFailure) }
            // Over the Details dialog the drawer needs a window layer of its own.
            if (browser && detailsUnderDrawer) org.viptv.app.features.sources.BrowserSourceDrawer(controller::backSources, drawer = drawer) else drawer()
        }
        val release = org.viptv.app.features.downloads.LocalDownloadActions.current
        if (!showingSources) release?.releasePrompt?.let { org.viptv.app.features.downloads.ReleaseFollowUpSheet(it, release) }
    }
}

// The player draws under the cutout and system bars, so the root must not pad it with the app background.
internal fun playerDrawsEdgeToEdge(screen: Screen, television: Boolean): Boolean = screen == Screen.Player && !television

internal fun barsFadeContent(television: Boolean, desktopChrome: Boolean, browser: Boolean, touch: Boolean, width: Dp): Boolean =
    !television && !desktopChrome && (touch || browser || width < 1000.dp)

private val PULL_REFRESH_SCREENS = setOf(Screen.Home, Screen.ContinueWatching, Screen.Library, Screen.History, Screen.Details)

// Compose re-sends the resting pointer as a synthetic move, so count only real presses, releases, scrolls and moves.
internal suspend fun AwaitPointerEventScope.observeViewerInput(activity: () -> Unit) {
    var last: List<Offset>? = null
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val at = event.changes.map { it.position }
        val type = event.type
        if (at != last || type == PointerEventType.Press ||
            type == PointerEventType.Release ||
            type == PointerEventType.Scroll) activity()
        last = at
    }
}
