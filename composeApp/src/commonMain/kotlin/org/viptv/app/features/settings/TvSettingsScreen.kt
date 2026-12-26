package org.viptv.app.features.settings

import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.connection.Profile
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.X
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.IntegrationConnection
import androidx.compose.foundation.text.selection.SelectionContainer
import org.viptv.app.components.TextButton
import org.viptv.app.components.TvPageEntry
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.requestPlacedFocus
import org.viptv.app.components.TvFocusAfterAnswer
import org.viptv.app.components.TvReplacedByAnswer
import org.viptv.app.components.TvRequestedFocus

@Composable
internal fun TvSettingsScreen(local: Boolean, addons: List<IntegrationConnection>, enabled: Set<String>, busy: Boolean, error: String?,
    notice: String?, install: (String) -> Unit, toggle: (String, Boolean) -> Unit, profiles: () -> Unit, leave: () -> Unit, profile: Profile?,
    initialSection: TvSettingsSection, prefs: TvSettingsPreferences?,
    change: ((TvSettingsPreferences, String) -> Unit)?, account: TvAccountInfo?, initialLeave: Boolean,
    sourceIntegrations: (@Composable (FocusRequester, FocusRequester, Float) -> Unit)?, gateways: (@Composable (FocusRequester, FocusRequester, Float) -> Unit)?,
    parental: (@Composable (FocusRequester, FocusRequester, Float) -> Unit)?,
    accountRequested: (() -> Unit)?, adminSettingsRequested: (() -> Unit)?, accountDashboard: (() -> Unit)?,
    accountAccessRequested: (() -> Unit)?, gatewaysRequested: (() -> Unit)?,
    dashboardAddress: String?, preferencesError: String?, retryPreferences: (() -> Unit)?,
    installWithCompletion: ((String, (Boolean) -> Unit) -> Unit)?,
    devicePlayback: DevicePlaybackState?,
    profilePage: (@Composable (FocusRequester, FocusRequester, Float, (TvSettingsSection) -> Unit) -> Unit)?,
    profileTitles: (@Composable (FocusRequester, FocusRequester, Float) -> Unit)?,
    tvDevices: (@Composable (FocusRequester, FocusRequester, Float, () -> Unit) -> Unit)?,
    vodMatches: (@Composable (FocusRequester, FocusRequester, Float) -> Unit)?,
    addonsManageable: Boolean,
    addonsProfileChangesAvailable: Boolean,
    addonsLoaded: Boolean, retryAddons: () -> Unit,
    addonTarget: String?,
    configurableAddons: Set<String>, configureAddon: (String) -> Unit,
    addonConfigure: org.viptv.app.state.AddonConfigureRequest?, dismissAddonConfigure: () -> Unit,
    removeAddon: (String) -> Unit,
    reorderAddons: ((List<String>) -> Unit)?,
    addonLogos: Map<String, String>, sectionShown: (String) -> Unit,
    addonTracking: Map<String, org.viptv.app.connection.AddonTrackingStatus>,
    previewAddon: (suspend (String) -> org.viptv.app.connection.AddonInstallPreview?)?,
    installWithConsent: ((String, org.viptv.app.connection.AddonInstallConsent?, (Boolean) -> Unit) -> Unit)?,
    setTrackingConsent: ((String, Boolean?, Boolean?) -> Unit)?,
    retryTrackingConsent: ((String) -> Unit)?,
    changeServer: (() -> Unit)?,
    addonInfo: Map<String, TvAddonInfo> = emptyMap(), placeholderQr: Boolean = false) {
    var section by remember { mutableStateOf(initialSection) }
    LaunchedEffect(section) { sectionShown(section.label) }
    var leaving by remember { mutableStateOf(initialLeave) }
    var leavingFromRail by remember { mutableStateOf(false) }
    var choice by remember { mutableStateOf<TvSettingsChoice?>(null) }
    var browserFallback by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var devicesPage by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var installPending by remember { mutableStateOf(false) }
    var installGeneration by remember { mutableIntStateOf(0) }
    var installPreview by remember { mutableStateOf<org.viptv.app.connection.AddonInstallPreview?>(null) }
    var installPreviewing by remember { mutableStateOf(false) }
    var installPreviewError by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { installGeneration++ } }
    val addonInstalling = installingAddon()
    val installBusy = busy || installPending || addonInstalling
    var address by remember { mutableStateOf("") }
    LaunchedEffect(confirming, address, previewAddon) {
        val trimmed = address.trim()
        if (!confirming || trimmed.isEmpty() || previewAddon == null) {
            installPreview = null
            installPreviewing = false
            installPreviewError = null
            return@LaunchedEffect
        }
        installPreview = null
        installPreviewing = true
        installPreviewError = null
        try {
            installPreview = previewAddon(trimmed)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            installPreviewError = e.message ?: "Could not check this add-on. Try again."
        } finally {
            installPreviewing = false
        }
    }
    val preferenceSection = section in listOf(TvSettingsSection.Playback, TvSettingsSection.Subtitles)
    val failedPreferences = preferenceSection && prefs == null && preferencesError != null && retryPreferences != null
    val missingPreferences = preferenceSection && (prefs == null || change == null) && !failedPreferences
    val missingAccount = section == TvSettingsSection.Account && !local && account == null && accountRequested != null
    val accountPending = section == TvSettingsSection.Account && !local && accountRequested != null && (busy || error != null)
    val openAccount: (() -> Unit)? = when {
        local -> ({ leaving = true })
        else -> accountDashboard?.let { dashboard -> { try { dashboard() } catch (_: Exception) { if (dashboardAddress != null) browserFallback = true } } }
            ?: dashboardAddress?.let { { browserFallback = true } }
    }
    LaunchedEffect(section, local) { if (section == TvSettingsSection.Account && !local) accountRequested?.invoke() }
    val shouldLoadAdminSettings = section == TvSettingsSection.Account && !local && adminSettingsRequested != null
    LaunchedEffect(shouldLoadAdminSettings) { if (shouldLoadAdminSettings) adminSettingsRequested?.invoke() }
    LaunchedEffect(section) { devicesPage = false }
    LaunchedEffect(section) { accountAccessRequested?.invoke() }
    LaunchedEffect(section) { if (section == TvSettingsSection.Gateways) gatewaysRequested?.invoke() }
    val sidebar = remember { FocusRequester() }; val first = remember { FocusRequester() }
    val signOutRow = remember { FocusRequester() }
    val rail = remember { PageRestoreState() }
    var onRail by remember { mutableStateOf(false) }
    TvPageEntry { (if (onRail) rail.focus else first).requestPlacedFocus() || sidebar.requestPlacedFocus() }
    var onReplaced by remember { mutableStateOf(false) }
    LaunchedEffect(leaving) {
        if (!leaving && leavingFromRail) { withFrameNanos { }; runCatching { signOutRow.requestFocus() }; leavingFromRail = false }
    }
    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(lineHeightStyle =
        LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None, LineHeightStyle.Mode.Fixed))) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.background)) {
        val scale = maxWidth / 1920.dp
        val covered = installing || (leaving && !leavingFromRail)
        val waiting = (missingPreferences || missingAccount) && error == null
        val landing = if (waiting && !onReplaced) sidebar else first
        TvRequestedFocus(landing, listOf(section, installing, devicesPage), enabled = !covered)
        key(section) {
            TvFocusAfterAnswer(listOf(failedPreferences, missingPreferences, missingAccount, waiting, accountPending,
                account?.allowNewAccounts != null), waiting = waiting,
                first = landing, section = sidebar, replaced = onReplaced, opensPage = !covered)
        }
        if (installing) {
            TvAddonEntryPage(address, { address = it }, installBusy, error, scale, placeholderQr,
                back = { if (!installBusy) { installGeneration++; confirming = false; installing = false } },
                install = { if (!busy && !installPending && address.isNotBlank()) confirming = true })
            if (confirming) TvAddonInstallConfirm(address.trim(), profile?.name, local, installBusy, scale,
                confirm = {
                    if (!busy && !installPending && address.isNotBlank()) {
                        val complete = installWithCompletion
                        if (complete == null) install(address.trim())
                        else {
                            installPending = true
                            val attempt = ++installGeneration
                            complete(address.trim()) { installed ->
                                if (attempt == installGeneration && installing) {
                                    installPending = false
                                    if (installed) { installGeneration++; confirming = false; address = ""; installing = false }
                                }
                            }
                        }
                    }
                },
                cancel = { if (!installBusy) { installGeneration++; confirming = false } },
                preview = installPreview,
                previewing = installPreviewing,
                previewError = installPreviewError,
                confirmWithConsent = installWithConsent?.let { submit ->
                    { consent ->
                        if (!busy && !installPending && address.isNotBlank()) {
                            installPending = true
                            val attempt = ++installGeneration
                            submit(address.trim(), consent) { installed ->
                                if (attempt == installGeneration && installing) {
                                    installPending = false
                                    if (installed) { installGeneration++; confirming = false; address = ""; installing = false }
                                }
                            }
                        }
                    }
                })
        } else Row(Modifier.fillMaxSize()) {
            val pageArea = Modifier.weight(1f).onFocusChanged { if (it.hasFocus) onRail = false }
                .padding(start = 80.dp * scale, end = 96.dp * scale, top = 96.dp * scale)
            TvSettingsSidebar(section, scale, sidebar, first, local, signOutRow, modal = leaving || choice != null || installing || browserFallback,
                changeServer = changeServer != null, restore = rail, reached = { onRail = true }) { chosen ->
                when (chosen) {
                    TvSettingsSection.SwitchProfile -> profiles()
                    TvSettingsSection.ChangeServer -> changeServer?.invoke()
                    TvSettingsSection.SignOut -> { leavingFromRail = true; leaving = true }
                    else -> section = chosen
                }
            }
            // Add-ons and the approved-titles page own a LazyColumn: nesting it in the page's scrolling column hands the list an infinite height.
            if (section == TvSettingsSection.Addons && !failedPreferences) Box(pageArea) {
                TvAddonSettings(addons, enabled, local, busy, scale, first, sidebar, addonInfo, toggle,
                    { installing = true }, placeholderQr, loaded = addonsLoaded, error = error, retry = retryAddons, manage = addonsManageable, profileChanges = addonsProfileChangesAvailable, logos = addonLogos,
                    initialAddonId = addonTarget, configurableAddons = configurableAddons, configure = configureAddon,
                    addonConfigure = addonConfigure, dismissConfigure = dismissAddonConfigure, remove = removeAddon,
                    reorder = reorderAddons,
                    addonTracking = addonTracking,
                    setTrackingConsent = setTrackingConsent,
                    retryTrackingConsent = retryTrackingConsent)
            }
            else if (section == TvSettingsSection.Parental && parental != null && !failedPreferences) Box(pageArea) {
                parental(first, sidebar, scale)
            }
            else if (section == TvSettingsSection.Profile && profileTitles != null) Box(pageArea) {
                profileTitles(first, sidebar, scale)
            }
            else if (section == TvSettingsSection.Sources && sourceIntegrations != null) Box(pageArea) {
                sourceIntegrations(first, sidebar, scale)
            }
            else if (section == TvSettingsSection.Gateways && gateways != null) Box(pageArea) {
                gateways(first, sidebar, scale)
            }
            else if (section == TvSettingsSection.VodMatches && vodMatches != null) Box(pageArea) {
                vodMatches(first, sidebar, scale)
            }
            else org.viptv.app.components.TvFocusColumn(pageArea) {
                if (failedPreferences || missingPreferences) TvReplacedByAnswer({ onReplaced = it }) {
                    if (failedPreferences) TvPreferencesFailure(section.label, requireNotNull(preferencesError), busy, scale, first, sidebar, retryPreferences)
                    else TvPreferencesMissing(section, busy, scale, first, sidebar, retryPreferences)
                }
                else when (section) {
                    TvSettingsSection.Playback -> {
                        val active = requireNotNull(change)
                        TvPlaybackSettings(profile?.name, requireNotNull(prefs), scale, first, sidebar, active,
                            { title, values, current, select -> choice = TvSettingsChoice(title, values, current, select) }, devicePlayback, profile?.id)
                    }
                    TvSettingsSection.Subtitles -> {
                        val active = requireNotNull(change)
                        TvSubtitleSettings(requireNotNull(prefs), scale, first, sidebar, active,
                            { title, values, current, select -> choice = TvSettingsChoice(title, values, current, select) })
                    }
                    TvSettingsSection.Addons -> { } // handled above: the add-on list scrolls itself
                    TvSettingsSection.Sources -> if (sourceIntegrations != null) sourceIntegrations(first, sidebar, scale) else {
                        Text("Source integrations", fontSize = (40 * scale).sp)
                        Spacer(Modifier.height(24.dp * scale))
                        Text("Unavailable on this connection.", color = Palette.secondary, fontSize = (22 * scale).sp)
                    }
                    TvSettingsSection.Gateways -> if (gateways == null) {
                        Text("Playback gateways", fontSize = (40 * scale).sp)
                        Spacer(Modifier.height(24.dp * scale))
                        Text("Unavailable on this connection.", color = Palette.secondary, fontSize = (22 * scale).sp)
                    }
                    TvSettingsSection.Parental -> if (parental != null) parental(first, sidebar, scale) else {
                        Text("Parental controls", fontSize = (40 * scale).sp)
                        Spacer(Modifier.height(24.dp * scale))
                        Text("Unavailable on this connection.", color = Palette.secondary, fontSize = (22 * scale).sp)
                    }
                    TvSettingsSection.Account -> if (devicesPage && tvDevices != null) tvDevices(first, sidebar, scale) { devicesPage = false }
                        else TvSettingsAccount(local, account, scale, first, sidebar, { leaving = true }, openAccount,
                            openDevices = if (tvDevices != null && !local) ({ devicesPage = true }) else null,
                            busy = busy, error = error,
                            retry = accountRequested?.let { reload -> { reload(); adminSettingsRequested?.invoke() } },
                            onReplaced = { onReplaced = it }, loadAllowNewAccounts = adminSettingsRequested)
                    TvSettingsSection.Display -> {
                        val display = LocalTvDisplayState.current ?: rememberTvDisplayState()
                        TvDisplaySettings(display.value, scale, first, sidebar,
                            { title, values, current, select -> choice = TvSettingsChoice(title, values, current, select) }, display::change)
                    }
                    TvSettingsSection.About -> TvAboutSettings(local, dashboardAddress, profile?.name, addons.size, enabled.size,
                        error, notice, scale, first, sidebar, openDashboard = accountDashboard)
                    TvSettingsSection.Profile -> profilePage?.invoke(first, sidebar, scale, { chosen -> section = chosen })
                    TvSettingsSection.VodMatches -> { }
                    TvSettingsSection.SwitchProfile, TvSettingsSection.ChangeServer, TvSettingsSection.SignOut -> { }
                }
                if (preferenceSection && section != TvSettingsSection.Subtitles && preferencesError != null && !failedPreferences) {
                    Text(preferencesError, Modifier.padding(top = 20.dp * scale), color = Palette.danger, fontSize = (22 * scale).sp)
                    TvPreferencesRetry(busy, scale, null, sidebar, retryPreferences)
                }
                notice?.let { Text(it, Modifier.padding(top = 20.dp * scale), color = Palette.danger, fontSize = (22 * scale).sp) }
                if (!section.drawsFailure) error?.let { Text(it, Modifier.padding(top = 20.dp * scale), color = Palette.danger, fontSize = (22 * scale).sp) }
            }
        }
        if (leaving) TvLeaveConfirmation(local, scale, { leaving = false; leave() }, { leaving = false })
        choice?.let { TvSettingsChoiceDialog(it, scale) { choice = null } }
        if (browserFallback) TvNoticeDialog(scale, "Open server dashboard",
            "Open this address in a browser on your phone or computer.", action = "Close",
            onDismiss = { browserFallback = false }) {
            dashboardAddress?.let { address -> SelectionContainer { Text(address, color = Palette.secondary,
                fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp) } }
        }
    }
    }
}
