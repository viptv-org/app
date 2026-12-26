package org.viptv.app.features.settings

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import org.viptv.app.components.LocalUnreadAccess
import org.viptv.app.components.getsFocusBack
import org.viptv.app.components.rememberUnreadAccess
import org.viptv.app.state.*
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.addonLogo
import org.viptv.app.connection.xtreamReadOnly
import org.viptv.app.connection.newRecoveryCode
import org.viptv.app.connection.stepUp
import org.viptv.app.connection.unlockParent
import org.viptv.app.connection.updateAccount
import org.viptv.app.features.live.LiveOrganizeScreen
import org.viptv.app.features.live.TvLiveOrganizeScreen

@Composable
internal fun SettingsRoute(state: ApplicationState, controller: ApplicationController, browser: Boolean, television: Boolean, compact: Boolean = false,
    desktop: Boolean = false, entryBackChanged: ((() -> Unit)?) -> Unit = {}) {
    val returnsToPlayer = state.settingsReturnsToPlayer
    var organizeOpen by remember { mutableStateOf(false) }
    val backStaysInSettings = organizeOpen || state.parentTitles != null || state.settingsPage?.parent() != null || returnsToPlayer
    DisposableEffect(backStaysInSettings, organizeOpen) {
        entryBackChanged(when {
            organizeOpen -> ({ organizeOpen = false })
            backStaysInSettings -> controller::navigateBack
            else -> null
        })
        onDispose { entryBackChanged(null) }
    }
    val deviceLink by controller.deviceLink.collectAsState()
    val devicePlayback = rememberDevicePlaybackState()
    val watchOnTvState = LocalWatchOnTv.current ?: rememberWatchOnTvState()
    val leave = { if (state.localMode) controller.changeServer() else controller.signOut() }
    val remote = controller.connection.takeUnless { state.localMode }
    val passkeyAuthenticator = org.viptv.app.connection.LocalPasskeyAuthenticator.current
    val accountScope = rememberCoroutineScope()
    val confirmations = remember(remote) { AccountConfirmations() }
    val passkeyModel = remember(remote, passkeyAuthenticator) { remote?.let { connection ->
        PasskeySettingsModel(org.viptv.app.connection.RemotePasskeyAccount(connection), passkeyAuthenticator, accountScope, confirmations,
            announce = { notice -> controller.showNotice(notice); controller.refreshAccountAccess() }, passwordSet = controller::savePassword) } }
    val accountIdentity = state.accountIdentity ?: state.accountDevices?.account
    val passkeyOnly = passkeyModel?.security?.let { !it.passwordLogin } ?: (accountIdentity?.security?.passwordLogin == false)
    val passwordPage: (@Composable (() -> Unit) -> Unit)? = remote?.takeUnless { passkeyOnly }?.let { connection ->
        { back -> ChangePasswordScreen(connection, back, changed = { controller.savePassword(it); controller.passwordChanged() }, compact = compact) } }
    val accountActions = remember(remote, passkeyAuthenticator) { remote?.let { connection -> AccountSecurityActions(
        saveName = { connection.updateAccount(name = it) },
        saveUsername = { connection.updateAccount(username = it) },
        makeRecoveryCode = { connection.newRecoveryCode() },
        stepUp = { password, code -> connection.stepUp(password, code) },
        unlockHousehold = { connection.unlockParent(it) },
        nameSaved = { controller.accountChanged(it, displayNameSavedNotice) },
        usernameSaved = { controller.accountChanged(it, usernameChangedNotice(it.username)) },
        recoveryCodeMade = controller::showNewRecoveryCode,
        changePassword = {
            val currentlyPasskeyOnly = passkeyModel?.security?.let { !it.passwordLogin }
                ?: ((controller.state.value.accountIdentity ?: controller.state.value.accountDevices?.account)?.security?.passwordLogin == false)
            if (!currentlyPasskeyOnly) controller.showSettingsPage(SettingsPage("Password"))
        },
        passkeyStepUp = passkeyAuthenticator.takeIf { it.available }?.let { authenticator ->
            suspend { org.viptv.app.connection.RemotePasskeyAccount(connection).stepUpWithPasskey(authenticator) } },
        openPasskeys = { controller.showSettingsPage(SettingsPage(passkeysSection)) }) } }
    val twoFactor = remote?.let { connection -> rememberTwoFactorState(connection, confirmations) { notice ->
        controller.showNotice(notice); controller.refreshAccountAccess() } }
    val accountRole = state.accountRole
    val ownerWrites = accountRole == "owner" || (state.accountIdentity != null && state.manageAccount)
    val integrationWrites = if (state.localMode) ownerWrites else state.managesOwnIntegrations
    val deviceCommands = remember(controller) { DeviceCommands(controller::renameDevice, controller::signOutDevice,
        controller::signOutOtherDevices, controller::signOutAllDevices) }
    val profileIntegrationWrites = if (state.localMode) ownerWrites else state.managesProfileIntegrations
    val ownWrites = if (state.localMode) ownerWrites else state.managesOwnAccount
    val ownGate = state.ownAccountGate
    val ownLockedNote = parentLockedNote.takeIf { ownGate == OwnAccountGate.ParentLocked }
    val xtreamCanManage = integrationWrites
    val unread = rememberUnreadAccess(state, controller)
    val xtreamManageNote = unread.sources?.note ?: state.sourcesReadOnlyNote(xtreamReadOnly)
    val logos = remember(remote) { remote?.let { connection -> AddonLogoSource { connection.addonLogo(it) } } }
    if (organizeOpen && !state.localMode) {
        if (television) TvLiveOrganizeScreen(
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
        ) else LiveOrganizeScreen(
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
        return
    }
    ReadMissingSettings(state, controller, pageReadsAddons = browser && !television)
    val syncSettings = SubtitleTimingSettings(state.playback.takeIf { returnsToPlayer },
        state.selectedProfile?.let(controller.sourceMemory::automaticSubtitleTiming), controller::setAutomaticSubtitleTiming,
        controller::adjustTimingFromSettings)
    CompositionLocalProvider(LocalAddonLogos provides logos, LocalUnreadAccess provides unread, LocalSubtitleTimingSettings provides syncSettings) {
    val escapeReturns = returnsToPlayer && (desktop || browser) && !television
    val keyboard = remember { FocusRequester() }
    var pageFocused by remember { mutableStateOf(false) }
    if (escapeReturns) LaunchedEffect(Unit) { keyboard.requestFocus() }
    Box(if (escapeReturns) Modifier.focusRequester(keyboard).onFocusChanged { pageFocused = it.isFocused }.getsFocusBack().focusable().onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || event.key != Key.Escape) false
        else { if (pageFocused) controller.navigateBack() else keyboard.requestFocus(); true }
    } else Modifier) {
    SettingsScreen(state.localMode, state.addons, state.enabledAddonIds, state.busy, state.error, state.sessionNotice,
        controller::installAddon, controller::toggleAddon, controller::removeAddon,
        { controller.navigate(Screen.Profiles) }, leave,
        state.profiles.find { it.id == state.selectedProfile }, controller::navigateBack, television,
        initialSection = state.settingsEntrySection ?: if (browser && !compact) "Devices" else null,
        page = state.settingsPage, pageChanged = controller::showSettingsPage,
        addonTarget = state.settingsAddonTarget,
        configurableAddons = state.configurableAddons,
        configureAddon = { controller.configureAddon(it, openInBrowser = !television) },
        configureAddonFailure = state.addonConfigure?.failure?.let { (state.addonConfigure?.addon ?: "") to it },
        retryConfigureAddon = { state.addonConfigure?.addon?.let { controller.configureAddon(it, openInBrowser = !television) } },
        addonConfigure = state.addonConfigure,
        dismissAddonConfigure = controller::dismissAddonConfigure,
        desktop = desktop, browser = browser,
        profilePage = { layout -> ProfilePageRoute(state, controller, layout) },
        profileTitles = if (state.parentTitles != null) ({ compact ->
            ParentTitlesSettings(requireNotNull(state.parentTitles), state.busy, state.error, controller::closeParentTitles,
                controller::searchParentTitles, controller::refreshApprovedTitles, controller::approveParentTitle,
                controller::revokeParentTitle, backLabel = "Back to Profile")
        }) else null,
        profileTitlesBack = controller::closeParentTitles,
        tvProfilePage = ({ first, sidebar, scale, openSection -> TvProfilePageRoute(state, controller, scale, first, sidebar, openSection) }),
        tvProfileTitles = if (state.parentTitles != null) ({ first, sidebar, scale ->
            ParentTitlesSettings(requireNotNull(state.parentTitles), state.busy, state.error, controller::closeParentTitles,
                controller::searchParentTitles, controller::refreshApprovedTitles, controller::approveParentTitle,
                controller::revokeParentTitle, first = first, backLabel = "Back to Profile", television = true, scale = scale,
                sidebar = sidebar, retry = controller::reloadParentTitles)
        }) else null,
        installWithCompletion = controller::installAddon,
        addonsRequested = if (browser) controller::refreshAddonConfiguration else null,
        accountAccessRequested = if (remote != null) controller::refreshAccountAccess else null,
        householdPin = ({ HouseholdPinSettings(state.parentSettings, state.busy, state.error,
            state.parentSettingsNotice, state.parentSettingsSaved, controller::refreshParentControls,
            controller::unlockParentControls, controller::changeParentPin, compact = compact, canManage = ownWrites,
            readOnlyNote = ownLockedNote ?: householdPinOwnerOnly) }),
        password = passwordPage,
        passkeys = passkeyModel?.let { model -> { pageCompact ->
            PasskeysPage(model, state.accountIdentity ?: state.accountDevices?.account, accountActions, confirmations, pageCompact) } },
        deleteAccount = controller.connection.takeUnless { state.localMode }?.let { _ -> { cancel: () -> Unit ->
            DeleteAccountScreen(state.accountIdentity, state.parentSettings?.parent?.pin_configured,
                state.busy, state.error, controller::refreshAccountDeletion, cancel,
                controller::deleteAccount, compact = compact)
        } },
        account = if (state.localMode) null else ({ AccountSecurityScreen(state.accountIdentity ?: state.accountDevices?.account,
            state.busy, state.error, controller::refreshAccounts, accountActions, compact = compact,
            passkeys = passkeyModel, confirmations = confirmations,
            allowNewAccounts = state.serverRegistrationEnabled.takeIf { state.isServerOwner },
            allowNewAccountsError = state.mutations.failure(ALLOW_NEW_ACCOUNTS_TARGET).takeIf { state.isServerOwner },
            loadAllowNewAccounts = if (state.isServerOwner) controller::refreshAdminServerSettings else null,
            setAllowNewAccounts = if (state.isServerOwner) controller::setAllowNewAccounts else null,
            twoFactor = twoFactor, allowNewAccountsFailed = state.serverRegistrationUnread && state.isServerOwner,
            allowNewAccountsAsked = state.serverRegistrationAsked) }),
        accountNote = accountSecurityNote(state.accountIdentity ?: state.accountDevices?.account),
        recoveryCode = state.newRecoveryCode?.let { code -> @Composable { pageCompact: Boolean ->
            NewRecoveryCodeScreen(code, pageCompact, controller::newRecoveryCodeSaved, controller::leaveNewRecoveryCode,
                server = controller.connection?.origin) } },
        recoveryCodeBack = controller::leaveNewRecoveryCode,
        sourceIntegrations = { first, sidebar, scale ->
            val profileName = state.profiles.find { it.id == state.selectedProfile }?.name
            val origin = controller.connection?.accountDashboardUrl?.trimEnd('/')
            val refreshSources: () -> Unit = if (state.localMode) controller::refreshSourceIntegrations else controller::refreshServerSources
            val openOrganize: (() -> Unit)? = if (!state.localMode && xtreamCanManage) ({
                organizeOpen = true
                controller.loadLiveOrganize()
            }) else null
            if (television) TvSourceIntegrations(state.sourceIntegrations, state.sourceIntegrationsLoaded, state.busy, state.sourceIntegrationError,
                refreshSources, { plugin, configuration, saved -> controller.configureSourceIntegration(plugin, configuration, saved) }, controller::removeSourceIntegration,
                scale, first, sidebar, profileName, integrationWrites,
                !state.localMode, state.xtreamConnections, state.xtreamConnectionsError, state.xtreamDefaultLive, state.xtreamNotice, xtreamCanManage, xtreamManageNote,
                controller::createXtreamConnection, controller::updateXtreamConnection, controller::replaceXtreamPassword,
                controller::syncXtreamConnection, controller::checkXtreamConnection, controller::setXtreamDefaultLive,
                controller::deleteXtreamConnection, onOpenLiveOrganize = openOrganize)
            else SourceIntegrationSettings(state.sourceIntegrations, state.sourceIntegrationsLoaded, state.busy, state.sourceIntegrationError,
                !state.localMode, state.xtreamConnections, state.xtreamConnectionsError, refreshSources, { plugin, configuration, saved -> controller.configureSourceIntegration(plugin, configuration, saved) }, controller::removeSourceIntegration,
                television = false, profileName = profileName, origin = origin, tvScale = scale, first = first, left = sidebar,
                canManage = integrationWrites, xtreamDefaultLive = state.xtreamDefaultLive,
                xtreamNotice = state.xtreamNotice, xtreamCanManage = xtreamCanManage, xtreamManageNote = xtreamManageNote,
                createXtream = controller::createXtreamConnection,
                updateXtream = controller::updateXtreamConnection, replaceXtreamPassword = controller::replaceXtreamPassword,
                syncXtream = controller::syncXtreamConnection, checkXtream = controller::checkXtreamConnection,
                setXtreamDefault = controller::setXtreamDefaultLive, removeXtream = controller::deleteXtreamConnection,
                onOpenLiveOrganize = openOrganize) },
        gateways = if (!state.localMode) ({ first, sidebar, scale -> GatewaySettings(
            state.gateways, state.gatewayChecks, state.gatewayGrants, state.busy, state.error, state.errorCode, state.gatewaysError,
            controller.connection?.takeUnless { state.localMode },
            controller::refreshGateways, controller::checkGateway, controller::setGatewayEnabled, controller::deleteGateway,
            controller::grantGatewayAccess, controller::revokeGatewayAccess, controller::loadGatewayGrants,
            television = television, scale = scale, first = first, left = sidebar, canManage = ownWrites,
            readOnlyNote = ownLockedNote, canShare = state.sharesGatewaysWithAllAccounts, share = controller::setGatewaySharing) }) else null,
        gatewaysRequested = if (!state.localMode) controller::refreshGateways else null,
        preferencesError = state.preferencesError, retryPreferences = controller::refreshPreferences,
        sectionPreferences = { section, compact ->
            val saveRow: (ProfilePreferences, String) -> Unit = { prefs, row -> controller.updatePreferences(prefs, row) }
            if (compact && !browser) PhoneProfilePreferences(section, state.preferences, state.busy, state.preferencesError ?: state.error,
                controller::refreshPreferences, controller::updatePreferences, devicePlayback, state.selectedProfile, saveRow)
            else ProfilePreferencesSettings(section, state.preferences, state.busy, state.preferencesError ?: state.error,
                controller::refreshPreferences, controller::updatePreferences, devicePlayback, state.selectedProfile, saveRow)
        },
        devices = if (!state.localMode) ({ compact, back -> AccountDevicesScreen(state.accountDevices, state.busy, state.error,
            controller::refreshAccountDevices, deviceCommands, compact, back,
            retryable = state.devicesRetryable) }) else null,
        addDevice = ({ compact, changeConnection -> AddDeviceScreen(controller.connection.takeUnless { state.localMode }, compact,
            deviceLink?.takeIf { it.delivered }?.code, controller::consumeDeviceCode, changeConnection) }),
        addonsManageable = integrationWrites, addonsProfileChangesAvailable = profileIntegrationWrites,
        reorderAddons = if (state.addonsReorderable) controller::reorderAddons else null,
        addonsLoaded = state.addonsLoaded, retryAddons = controller::refreshAddons,
        addonLogos = state.addonLogos,
        addonTracking = state.addonTracking,
        previewAddon = if (!state.localMode) controller::previewAddon else null,
        installWithConsent = controller::installAddon,
        setTrackingConsent = if (!state.localMode) controller::setAddonTrackingConsent else null,
        retryTrackingConsent = { addonId -> controller.retryMutation(addonTrackingTarget(addonId)) },
        stremioImport = if (stremioImportAvailable(state, television, desktop)) ({ compact, back, manageAddons ->
            StremioImportRoute(state, controller, compact, back, manageAddons) }) else null,
        serverAddress = controller.connection?.accountDashboardUrl,
        tvAccount = (state.accountIdentity ?: state.accountDevices?.account)?.let {
            TvAccountInfo(it.name, it.username, it.role, security = it.security,
                allowNewAccounts = state.serverRegistrationEnabled.takeIf { state.isServerOwner },
                allowNewAccountsFailed = state.serverRegistrationUnread && state.isServerOwner, allowNewAccountsAsked = state.serverRegistrationAsked)
        },
        accountRequested = if (!state.localMode) controller::refreshAccountIdentity else null,
        adminSettingsRequested = if (state.isServerOwner) controller::refreshAdminServerSettings else null,
        accountDashboard = controller.connection?.accountDashboardUrl?.let { url -> { org.viptv.app.connection.openAccountAuthorization(url) } },
        tvPreferences = state.preferences?.preferences?.tvSettings(),
        changeTvPreferences = { prefs, row -> controller.updatePreferences(prefs.profilePreferences(state.preferences?.preferences ?: ProfilePreferences()), row) },
        parentalBack = if (state.parentTitles != null) controller::closeParentTitles else null,
        parental = {
            if (!state.localMode && state.parentTitles != null) ParentTitlesSettings(state.parentTitles, state.busy, state.error,
                controller::closeParentTitles, controller::searchParentTitles, controller::refreshApprovedTitles,
                controller::approveParentTitle, controller::revokeParentTitle, controller::blockParentTitle,
                controller::unblockParentTitle, controller::refreshBlockedTitles)
            else if (!state.localMode) ParentControlsSettings(state.parentSettings, state.parentControls, state.busy, state.error,
                state.parentSettingsNotice, state.parentSettingsSaved, controller::refreshParentControls,
                controller::unlockParentControls, controller::changeKidsPolicy,
                controller::changeProfileLeavePin, controller::openParentTitles,
                openHouseholdPin = { controller.showSettingsPage(SettingsPage("Household PIN")) }, compact = compact,
                asked = state.parentControlsAsked, ask = controller::askForProfileControls)
            else ParentControlsNative({ controller.navigate(Screen.Profiles) }, compact = compact)
        },
        tvParental = ({ first: FocusRequester, sidebar: FocusRequester, scale: Float ->
            if (state.localMode) TvParentalLocalSettings(scale, first, sidebar) { controller.navigate(Screen.Profiles) }
            else if (state.parentTitles != null) ParentTitlesSettings(state.parentTitles, state.busy, state.error,
                controller::closeParentTitles, controller::searchParentTitles, controller::refreshApprovedTitles,
                controller::approveParentTitle, controller::revokeParentTitle, controller::blockParentTitle,
                controller::unblockParentTitle, controller::refreshBlockedTitles, first, television = true, scale = scale,
                sidebar = sidebar, retry = controller::reloadParentTitles)
            else TvParentControlsSettings(state.parentSettings, state.parentControls, state.busy, state.error,
                state.parentSettingsNotice, state.parentSettingsSaved, controller::refreshParentControls,
                controller::unlockParentControls, controller::changeParentPin, controller::changeKidsPolicy,
                controller::changeProfileLeavePin, controller::openParentTitles, first, sidebar, scale,
                asked = state.parentControlsAsked, ask = controller::askForProfileControls)
        }),
        tvDevices = if (!state.localMode) ({ first, sidebar, scale, back ->
            TvAccountDevices(state.accountDevices, state.busy, state.error, controller::refreshAccountDevices, scale, first, sidebar, back,
                retryable = state.devicesRetryable, commands = deviceCommands)
        }) else null,
        returnToPlayer = if (returnsToPlayer) controller::navigateBack else null, tvDevicePlayback = devicePlayback,
        watchOnTvValue = watchOnTvValue(watchOnTvState.value),
        watchOnTvSettings = { compact, back -> WatchOnTvSettings(watchOnTvState, compact, back) },
        vodMatches = if (remote != null) ({ pageCompact -> VodMatchesRoute(state, controller, pageCompact) }) else null,
        tvVodMatches = if (remote != null) ({ first, sidebar, scale -> TvVodMatchesRoute(state, controller, scale, first, sidebar) }) else null,
        changeServer = controller::changeServer.takeIf { !browser && !state.localMode && (remote != null || state.offlineSession) })
    }
    }
}

// Opening a page cancels the read before it, so that read's data may never have arrived.
@Composable
private fun ReadMissingSettings(state: ApplicationState, controller: ApplicationController, pageReadsAddons: Boolean) {
    val section = state.settingsPage?.section
    val read: (() -> Unit)? = when (section) {
        "Add-ons" -> if (!state.addonsLoaded && !pageReadsAddons) controller::refreshAddons else null
        "Source integrations" ->
            if (state.localMode && !state.sourceIntegrationsLoaded && state.sourceIntegrationError == null) controller::refreshSourceIntegrations else null
        "Playback", "Subtitles & audio" -> if (state.preferences == null && state.preferencesError == null) controller::refreshPreferences else null
        "Gateways", TvSettingsSection.Gateways.label ->
            if (!state.localMode && state.gateways == null && state.gatewaysError == null) controller::refreshGateways else null
        else -> null
    }
    var asked by remember(section) { mutableStateOf(false) }
    LaunchedEffect(section, read != null, state.busy, state.error) {
        if (controller.state.value.busy) asked = true
        else if (read != null && (!asked || state.error == null)) { asked = true; read() }
    }
}

internal fun stremioImportAvailable(state: ApplicationState, television: Boolean, desktop: Boolean) =
    !television && !desktop && !state.localMode

@Composable
private fun VodMatchesRoute(state: ApplicationState, controller: ApplicationController, compact: Boolean = false) {
    LaunchedEffect(Unit) { controller.openVodMatches() }
    DisposableEffect(Unit) { onDispose { controller.closeVodMatches() } }
    VodMatchesSettings(state.vodMatches ?: VodMatchesState(), controller::updateVodMatchProvider, controller::updateVodMatchType,
        controller::searchVodMatches, controller::loadMoreVodMatches, controller::refreshVodMatches,
        controller::openVodMatchForm, controller::closeVodMatchForm, controller::changeVodMatchMetadata,
        controller::saveVodMatch, compact = compact, canManage = state.managesOwnIntegrations,
        readOnlyNote = state.sourcesReadOnlyNote(vodMatchesReadOnly))
}

@Composable
private fun TvVodMatchesRoute(state: ApplicationState, controller: ApplicationController, scale: Float,
    first: FocusRequester, sidebar: FocusRequester) {
    LaunchedEffect(Unit) { controller.openVodMatches() }
    DisposableEffect(Unit) { onDispose { controller.closeVodMatches() } }
    TvVodMatchesSettings(state.vodMatches ?: VodMatchesState(), scale, first, sidebar, controller::updateVodMatchProvider,
        controller::updateVodMatchType, controller::searchVodMatches, controller::openVodMatchForm,
        controller::loadMoreVodMatches, controller::refreshVodMatches, controller::closeVodMatchForm,
        controller::changeVodMatchMetadata, controller::saveVodMatch, canManage = state.managesOwnIntegrations,
        readOnlyNote = state.sourcesReadOnlyNote(vodMatchesReadOnly))
}

@Composable
private fun StremioImportRoute(state: ApplicationState, controller: ApplicationController, compact: Boolean, back: (() -> Unit)?,
    manageAddons: () -> Unit) {
    val profile = state.profiles.find { it.id == state.selectedProfile }
    val restricted = state.profileManagement?.profiles?.find { it.id == state.selectedProfile }?.kids == true
    val remote = controller.connection
    val session = remember(controller, remote, state.selectedProfile, restricted) { controller.openStremioImport(restricted) }
    DisposableEffect(session) { onDispose { session?.let(controller::closeStremioImport) } }
    StremioImportScreen(session, profile?.name, compact, back, manageAddons)
}
