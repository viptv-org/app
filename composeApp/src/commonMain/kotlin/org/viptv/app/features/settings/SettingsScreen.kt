package org.viptv.app.features.settings

import org.viptv.app.components.rememberPageListState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import org.viptv.app.components.pageBottomClearance
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.connection.Profile
import org.viptv.app.state.SettingsPage
import org.viptv.app.state.newRecoveryCodeSection
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.app.components.TextButton
import org.viptv.app.components.BackControl
import org.viptv.app.components.LocalBarsFadeContent
import org.viptv.app.components.ScrollEdge
import org.viptv.app.components.ScrollEdgeFade
import org.viptv.app.components.pageGutter
import org.viptv.app.components.paneFitsBesideList
import org.viptv.app.components.textChromeWidth

@Composable
internal fun SettingsScreen(local: Boolean, addons: List<IntegrationConnection>, enabledAddonIds: Set<String>, busy: Boolean,
    error: String?, sessionNotice: String?, install: (String) -> Unit, toggle: (String, Boolean) -> Unit,
    remove: (String) -> Unit, profiles: () -> Unit, leave: () -> Unit, profile: Profile? = null,
    leaveSettings: () -> Unit = {}, television: Boolean = false, initialSection: String? = null, initialLeave: Boolean = false, account: (@Composable () -> Unit)? = null, sourceIntegrations: (@Composable (androidx.compose.ui.focus.FocusRequester, androidx.compose.ui.focus.FocusRequester, Float) -> Unit)? = null, preferences: (@Composable () -> Unit)? = null, gateways: (@Composable (androidx.compose.ui.focus.FocusRequester, androidx.compose.ui.focus.FocusRequester, Float) -> Unit)? = null,
    devices: (@Composable (Boolean, (() -> Unit)?) -> Unit)? = null, addonsRequested: (() -> Unit)? = null,
    tvPreferences: TvSettingsPreferences? = null, changeTvPreferences: ((TvSettingsPreferences, String) -> Unit)? = null,
    serverAddress: String? = null,
    tvAccount: TvAccountInfo? = null, accountRequested: (() -> Unit)? = null, adminSettingsRequested: (() -> Unit)? = null, accountDashboard: (() -> Unit)? = null,
    householdPin: (@Composable () -> Unit)? = null,
    password: (@Composable (() -> Unit) -> Unit)? = null, accountAccessRequested: (() -> Unit)? = null,
    accountNote: String? = null, recoveryCode: (@Composable (Boolean) -> Unit)? = null, recoveryCodeBack: (() -> Unit)? = null,
    gatewaysRequested: (() -> Unit)? = null,
    deleteAccount: (@Composable (() -> Unit) -> Unit)? = null,
    passkeys: (@Composable (Boolean) -> Unit)? = null,
    parentalBack: (() -> Unit)? = null, parental: (@Composable () -> Unit)? = null, tvParental: (@Composable (androidx.compose.ui.focus.FocusRequester, androidx.compose.ui.focus.FocusRequester, Float) -> Unit)? = null,
    preferencesError: String? = null, retryPreferences: (() -> Unit)? = null,
    sectionPreferences: (@Composable (String, Boolean) -> Unit)? = null,
    installWithCompletion: ((String, (Boolean) -> Unit) -> Unit)? = null,
    stremioImport: (@Composable (Boolean, (() -> Unit)?, () -> Unit) -> Unit)? = null,
    addDevice: (@Composable (Boolean, () -> Unit) -> Unit)? = null,
    page: SettingsPage? = null, pageChanged: ((SettingsPage) -> Unit)? = null,
    returnToPlayer: (() -> Unit)? = null,
    tvDevicePlayback: DevicePlaybackState? = null,
    desktop: Boolean = false, profilePage: (@Composable (SettingsLayout) -> Unit)? = null,
    profileTitles: (@Composable (Boolean) -> Unit)? = null, profileTitlesBack: (() -> Unit)? = null,
    tvProfilePage: (@Composable (androidx.compose.ui.focus.FocusRequester, androidx.compose.ui.focus.FocusRequester, Float, (TvSettingsSection) -> Unit) -> Unit)? = null,
    tvProfileTitles: (@Composable (androidx.compose.ui.focus.FocusRequester, androidx.compose.ui.focus.FocusRequester, Float) -> Unit)? = null,
    tvDevices: (@Composable (androidx.compose.ui.focus.FocusRequester, androidx.compose.ui.focus.FocusRequester, Float, () -> Unit) -> Unit)? = null,
    browser: Boolean = false,
    vodMatches: (@Composable (Boolean) -> Unit)? = null,
    tvVodMatches: (@Composable (androidx.compose.ui.focus.FocusRequester, androidx.compose.ui.focus.FocusRequester, Float) -> Unit)? = null,
    watchOnTvValue: String = "Off",
    watchOnTvSettings: (@Composable (Boolean, () -> Unit) -> Unit)? = null,
    addonsManageable: Boolean = true,
    addonsProfileChangesAvailable: Boolean = addonsManageable,
    addonsLoaded: Boolean = true, retryAddons: () -> Unit = {},
    addonTarget: String? = null,
    configurableAddons: Set<String> = emptySet(), configureAddon: (String) -> Unit = {},
    configureAddonFailure: Pair<String, String>? = null, retryConfigureAddon: () -> Unit = {},
    addonConfigure: org.viptv.app.state.AddonConfigureRequest? = null, dismissAddonConfigure: () -> Unit = {},
    addonLogos: Map<String, String> = emptyMap(), reorderAddons: ((List<String>) -> Unit)? = null,
    addonTracking: Map<String, org.viptv.app.connection.AddonTrackingStatus> = emptyMap(),
    previewAddon: (suspend (String) -> org.viptv.app.connection.AddonInstallPreview?)? = null,
    installWithConsent: ((String, org.viptv.app.connection.AddonInstallConsent?, (Boolean) -> Unit) -> Unit)? = null,
    setTrackingConsent: ((String, Boolean?, Boolean?) -> Unit)? = null,
    retryTrackingConsent: ((String) -> Unit)? = null,
    changeServer: (() -> Unit)? = null) {
    if (television) {
        TvSettingsScreen(local, addons, enabledAddonIds, busy, error, sessionNotice, install, toggle, profiles, leave, profile,
            initialSection = TvSettingsSection.entries.firstOrNull { it.label == initialSection && !it.leavesSettings } ?: TvSettingsSection.Playback,
            prefs = tvPreferences, change = changeTvPreferences, account = tvAccount, initialLeave = initialLeave,
            sourceIntegrations = sourceIntegrations, gateways = gateways, parental = tvParental,
            accountRequested = accountRequested, adminSettingsRequested = adminSettingsRequested, accountDashboard = accountDashboard,
            accountAccessRequested = accountAccessRequested, gatewaysRequested = gatewaysRequested,
            dashboardAddress = serverAddress, preferencesError = preferencesError, retryPreferences = retryPreferences,
            installWithCompletion = installWithCompletion, devicePlayback = tvDevicePlayback,
            profilePage = tvProfilePage, profileTitles = tvProfileTitles, tvDevices = tvDevices, vodMatches = tvVodMatches,
            addonsManageable = addonsManageable, addonsProfileChangesAvailable = addonsProfileChangesAvailable,
            addonsLoaded = addonsLoaded, retryAddons = retryAddons, addonTarget = addonTarget,
            configurableAddons = configurableAddons, configureAddon = configureAddon,
            addonConfigure = addonConfigure, dismissAddonConfigure = dismissAddonConfigure, removeAddon = remove, reorderAddons = reorderAddons,
            addonLogos = addonLogos,
            sectionShown = { label -> pageChanged?.invoke(SettingsPage(label)) },
            addonTracking = addonTracking,
            previewAddon = previewAddon,
            installWithConsent = installWithConsent,
            setTrackingConsent = setTrackingConsent,
            retryTrackingConsent = retryTrackingConsent, changeServer = changeServer)
        return
    }
    val unusedRequester = remember { androidx.compose.ui.focus.FocusRequester() }
    val phoneSourceIntegrations: (@Composable () -> Unit)? = sourceIntegrations?.let { render -> { render(unusedRequester, unusedRequester, 1f) } }
    val phoneGateways: (@Composable () -> Unit)? = gateways?.let { render -> { render(unusedRequester, unusedRequester, 1f) } }
    var localPage by remember { mutableStateOf<SettingsPage?>(null) }
    val watchOnTv = rememberWatchOnTvAvailable() && !browser && watchOnTvSettings != null
    val downloads = org.viptv.app.features.downloads.LocalDownloadActions.current?.downloads
    val savedPage = if (pageChanged != null) page else localPage
    // A session that cannot approve a device keeps no page for it, so a sign-in link that arrived before the role was known lands on the list.
    val current = (savedPage ?: SettingsPage(initialSection))
        .takeUnless { it.section == addDeviceSection && addDevice == null }
        ?.let { if (it.section == "Password" && password == null) SettingsPage(if (account != null) "Account" else null) else it }
        ?: SettingsPage()
    val section = current.section
    val show: (SettingsPage) -> Unit = pageChanged ?: { localPage = it }
    var leaving by remember { mutableStateOf(initialLeave) }
    val listState = rememberPageListState()
    val sidebarListState = rememberPageListState()
    var addonsRequestedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(section) { accountAccessRequested?.invoke() }
    LaunchedEffect(Unit) { addonsRequested?.invoke(); addonsRequestedOnce = true }
    LaunchedEffect(section) { if (section == "Add-ons" && addonsRequestedOnce) addonsRequested?.invoke() }
    LaunchedEffect(section) { if (section == "Gateways") gatewaysRequested?.invoke() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 640.dp
        val webAccount = browser && !compact && !local
        val layout = when {
            compact -> SettingsLayout.Phone
            webAccount -> SettingsLayout.Web
            desktop -> SettingsLayout.Desktop
            else -> SettingsLayout.Tablet
        }
        val gutter = if (webAccount) pageGutter(television = false, tablet = false, browser = browser, maxWidth) else 0.dp
        val listWidth = when {
            compact -> 0.dp
            webAccount -> 240.dp + 48.dp
            else -> textChromeWidth(layout.railMetrics().width)
        }
        val onePane = !compact && !paneFitsBesideList(maxWidth - gutter * 2, listWidth)
        val solo = compact || onePane
        val rows = availableRows(parental != null, stremioImport != null, preferences != null || sectionPreferences != null,
            account != null, devices != null, addDevice != null, information = true,
            householdPin = householdPin != null, sourceIntegrations = sourceIntegrations != null,
            deleteAccount = deleteAccount != null,
            gateways = gateways != null, vodMatches = vodMatches != null,
            watchOnTv = watchOnTv, downloads = downloads != null, changeServer = changeServer != null)
        val root = initialSection.takeIf { returnToPlayer != null }
        val shown = current.laidOut(solo, root)
        SideEffect { if (savedPage != shown) show(shown) }
        val open: (String?) -> Unit = { show(SettingsPage(it).laidOut(solo, root)) }
        val choose: (String) -> Unit = { if (it == SettingsRow.ChangeServer.key) changeServer?.invoke() else open(it) }
        val back: () -> Unit = {
            val parent = shown.parent()
            when {
                parent != null -> show(parent)
                returnToPlayer != null && section == root -> returnToPlayer()
                else -> show(SettingsPage())
            }
        }
        val sidebarSection = if (onePane) "" else current.openedFrom ?: section ?: SettingsRow.Addons.key
        val backLabel = if (returnToPlayer != null && section == root) "Back to player" else null
        val paneStyle = if (!compact && !webAccount) layout.paneStyle() else null
        CompositionLocalProvider(LocalSettingsPaneStyle provides paneStyle) {
        Row(Modifier.fillMaxSize().then(if (webAccount) Modifier.padding(horizontal = gutter, vertical = 32.dp) else Modifier)) {
            if (webAccount) {
                if (!onePane || section == null) {
                    AccountSettingsSidebar(sidebarSection, profile, settingsSections(rows), local, profiles, choose, { leaving = true }, fullWidth = onePane)
                }
                if (!onePane) Spacer(Modifier.width(48.dp))
            } else if (!compact && (!onePane || section == null)) {
                SettingsSidebar(sidebarSection, profile, layout, settingsSections(rows), local, profiles, choose, { leaving = true }, fullWidth = onePane, listState = sidebarListState)
            }
            if (!(onePane && section == null)) Box(Modifier.weight(1f, fill = !webAccount || onePane).then(if (webAccount) Modifier.widthIn(max = 760.dp) else Modifier)) {
                when {
                    compact && section == null -> PhoneSettings(profile, addons.size, local, sessionNotice, profiles,
                        { open("Add-ons") }, { leaving = true }, back = leaveSettings, account = account?.let { { open("Account") } }, devices = devices?.let { { open("Devices") } }, stremioImport = stremioImport?.let { { open(stremioImportSection) } }, preferences = if (preferences != null || sectionPreferences != null) ({ open(it) }) else null, parental = parental?.let { { open("Parental controls") } }, information = { open(it) }, addDevice = addDevice?.let { { open(addDeviceSection) } }, householdPin = householdPin?.let { { open("Household PIN") } }, sourceIntegrations = if (sourceIntegrations != null) ({ open("Source integrations") }) else null, gateways = if (gateways != null) ({ open("Gateways") }) else null, deleteAccount = deleteAccount?.let { { open("Delete account") } }, profilePage = profilePage?.let { { open("Profile") } }, vodMatches = vodMatches?.let { { open("VOD matches") } }, downloads = downloads?.let { { open(downloadsSection) } }, watchOnTv = watchOnTv, watchOnTvValue = watchOnTvValue, openWatchOnTv = if (watchOnTvSettings != null) ({ open("Watch on TV") }) else null, listState = listState, accountNote = accountNote, display = { open(displaySection) }, changeServer = changeServer)
                    (section ?: "Add-ons") == "Add-ons" -> AddonSettings(local, addons, enabledAddonIds, busy, error,
                        sessionNotice, install, toggle, remove, if (compact || onePane) back else null,
                        managementAvailable = addonsManageable,
                        profileChangesAvailable = addonsProfileChangesAvailable, inventoryLoaded = addonsLoaded, retryInventory = retryAddons,
                        logos = addonLogos,
                        installWithCompletion = installWithCompletion,
                        initialAddonId = addonTarget,
                        configurableAddons = configurableAddons,
                        configure = configureAddon,
                        configureFailure = configureAddonFailure,
                        retryConfigure = retryConfigureAddon,
                        reorder = reorderAddons,
                        addonTracking = addonTracking,
                        previewAddon = previewAddon,
                        installWithConsent = installWithConsent,
                        setTrackingConsent = setTrackingConsent,
                        retryTrackingConsent = retryTrackingConsent,
                        profileId = profile?.id,
                        useDetailsSheet = layout == SettingsLayout.Phone || layout == SettingsLayout.Tablet)
                    section == "Profile" && profileTitles != null -> SettingsDetailContent(compact, profileTitlesBack ?: back) { profileTitles(compact) }
                    section == "Profile" && profilePage != null -> SettingsDetailContent(compact, back, title = "Profile", backBar = onePane) { profilePage(layout) }
                    section == "Parental controls" && parental != null -> SettingsDetailContent(compact, parentalBack ?: back, title = if (parentalBack == null) "Parental controls" else null, backBar = onePane && parentalBack == null, content = parental)
                    section == "Account" && account != null -> SettingsDetailContent(compact, back, title = accountSecurityTitle, backBar = onePane, content = account)
                    section == newRecoveryCodeSection && recoveryCode != null -> SettingsDetailContent(compact, recoveryCodeBack ?: back, title = saveRecoveryCodeTitle, backBar = onePane) { recoveryCode(compact) }
                    section == "Password" && password != null -> SettingsDetailContent(compact, back, title = "Change password", backBar = onePane) { password(back) }
                    section == passkeysSection && passkeys != null -> SettingsDetailContent(compact, back, title = passkeysSection, backBar = onePane) { passkeys(compact) }
                    section == "Household PIN" && householdPin != null -> SettingsDetailContent(compact, back, title = "Household PIN", backBar = onePane, content = householdPin)
                    section == "Delete account" && deleteAccount != null -> SettingsDetailContent(compact, back, title = "Delete account", backBar = onePane) {
                        val cancel: () -> Unit = if (compact || onePane) back else ({ open("Account") })
                        deleteAccount(cancel)
                    }
                    section == "Source integrations" && phoneSourceIntegrations != null -> SettingsDetailContent(compact, back, title = "Source integrations", backBar = onePane) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(settingsPanePadding(compact)).pageBottomClearance()) {
                            phoneSourceIntegrations.invoke()
                        }
                    }
                    section == "VOD matches" && vodMatches != null -> SettingsDetailContent(compact, back, title = "VOD matches", backBar = onePane) { vodMatches(compact) }
                    section == "Gateways" && phoneGateways != null -> SettingsDetailContent(compact, back, title = "Playback gateways", backBar = onePane) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(settingsPanePadding(compact)).pageBottomClearance()) {
                            phoneGateways.invoke()
                        }
                    }
                    section == "Devices" && devices != null -> devices(compact, if (compact || onePane) back else null)
                    section == stremioImportSection && stremioImport != null -> Box(if (!compact && !webAccount) Modifier.padding(32.dp) else Modifier) {
                        stremioImport(compact, if (compact || onePane) ({ back() }) else null) { open("Add-ons") }
                    }
                    section in listOf("Playback", "Subtitles & audio") && (preferences != null || sectionPreferences != null) -> SettingsDetailContent(compact, back, title = requireNotNull(section), backLabel = backLabel, backBar = onePane) {
                        if (sectionPreferences != null) sectionPreferences(requireNotNull(section), compact) else preferences?.invoke()
                    }
                    section == addDeviceSection && addDevice != null -> SettingsDetailContent(compact, back, backBar = onePane) { addDevice(compact) { leaving = true } }
                    section == downloadsSection && downloads != null -> SettingsDetailContent(compact, back, title = downloadsSection, backBar = onePane) {
                        org.viptv.app.features.downloads.DownloadSettingsPage(downloads, compact)
                    }
                    section == displaySection -> SettingsDetailContent(compact, back, title = displaySection, backBar = onePane) { DisplaySettingsPage(compact) }
                    section == "Watch on TV" && watchOnTvSettings != null -> SettingsDetailContent(compact, back, title = "Watch on TV", backBar = onePane) { watchOnTvSettings.invoke(compact, back) }
                    section in listOf("Help", "About") -> SettingsDetailContent(compact, back, title = if (section == "About") "About VIPTV" else "Help", backBar = onePane) {
                        SettingsInformation(requireNotNull(section), local, serverAddress, compact, openSection = { open(it) })
                    }
                    section == licenceSection -> SettingsDetailContent(compact, back, title = licenceSection) { LicenceListPage(compact, back) }
                }
            }
        }
        }
        if (leaving) SettingsLeaveDialog(local, compact, busy, error, { leaving = false }, leave)
    }
}

internal const val stremioImportSection = "Import from Stremio"
internal const val addDeviceSection = "Add a device"
internal const val xtreamConnectionsSection = "Xtream connections"

@Composable
internal fun SettingsPageHeader(compact: Boolean, back: () -> Unit, title: String, backLabel: String? = null) {
    if (!compact && backLabel == null) return
    if (compact && backLabel != null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            BackControl(back, label = backLabel)
            Text(title, Modifier.fillMaxWidth().padding(bottom = 8.dp), fontSize = 17.sp, fontWeight = FontWeight.Bold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        return
    }
    Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = if (compact) 16.dp else 0.dp)) {
        BackControl(back, Modifier.align(Alignment.CenterStart), label = backLabel, desktop = !compact)
        if (compact) Text(title, Modifier.align(Alignment.Center), fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SettingsDetailContent(compact: Boolean, back: () -> Unit, title: String? = null, backLabel: String? = null,
    backBar: Boolean = false, content: @Composable () -> Unit) {
    val scrolled = remember { mutableStateOf(false) }
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < 0f) scrolled.value = true
                return Offset.Zero
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0f) scrolled.value = false
                return Offset.Zero
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (title != null && compact) SettingsPageHeader(true, back, title, backLabel)
        else if (title != null && backLabel != null) SettingsPageHeader(false, back, title, backLabel)
        else if (compact || backLabel != null || backBar) Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .padding(horizontal = if (compact) 16.dp else if (backBar) settingsPaneHorizontalPadding(compact) else 0.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BackControl(back, label = backLabel, desktop = !compact)
        }
        Box(Modifier.weight(1f).nestedScroll(connection)) {
            content()
            if (LocalBarsFadeContent.current && scrolled.value) ScrollEdgeFade(ScrollEdge.Top, Modifier.align(Alignment.TopCenter))
        }
    }
}
