package org.viptv.app

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.focus.FocusRequester
import org.viptv.app.components.rememberPageListState
import org.viptv.app.connection.AddonInstallConsent
import org.viptv.app.connection.AddonInstallPreview
import org.viptv.app.connection.AddonTrackingStatus
import org.viptv.app.connection.Profile
import org.viptv.app.features.settings.AddonSettings
import org.viptv.app.features.settings.DevicePlaybackState
import org.viptv.app.features.settings.PhoneSettings
import org.viptv.app.features.settings.TvAccountInfo
import org.viptv.app.features.settings.TvAddonInfo
import org.viptv.app.features.settings.TvAddonSettings
import org.viptv.app.features.settings.TvSettingsPreferences
import org.viptv.app.features.settings.TvSettingsScreen
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.state.AddonConfigureRequest
import org.viptv.engine.wire.IntegrationConnection

@Composable
internal fun TvSettingsFixture(local: Boolean, addons: List<IntegrationConnection>, enabled: Set<String>, busy: Boolean, error: String?,
    notice: String?, install: (String) -> Unit, toggle: (String, Boolean) -> Unit, profiles: () -> Unit, leave: () -> Unit, profile: Profile?,
    initialSection: TvSettingsSection = TvSettingsSection.Playback, prefs: TvSettingsPreferences? = null,
    change: ((TvSettingsPreferences, String) -> Unit)? = null, addonInfo: Map<String, TvAddonInfo> = emptyMap(), account: TvAccountInfo? = null,
    initialLeave: Boolean = false, placeholderQr: Boolean = false,
    sourceIntegrations: (@Composable (FocusRequester, FocusRequester, Float) -> Unit)? = null,
    gateways: (@Composable (FocusRequester, FocusRequester, Float) -> Unit)? = null,
    parental: (@Composable (FocusRequester, FocusRequester, Float) -> Unit)? = null,
    accountRequested: (() -> Unit)? = null, adminSettingsRequested: (() -> Unit)? = null, accountDashboard: (() -> Unit)? = null,
    accountAccessRequested: (() -> Unit)? = null, gatewaysRequested: (() -> Unit)? = null,
    dashboardAddress: String? = null, preferencesError: String? = null, retryPreferences: (() -> Unit)? = null,
    installWithCompletion: ((String, (Boolean) -> Unit) -> Unit)? = null, devicePlayback: DevicePlaybackState? = null,
    profilePage: (@Composable (FocusRequester, FocusRequester, Float, (TvSettingsSection) -> Unit) -> Unit)? = null,
    profileTitles: (@Composable (FocusRequester, FocusRequester, Float) -> Unit)? = null,
    tvDevices: (@Composable (FocusRequester, FocusRequester, Float, () -> Unit) -> Unit)? = null,
    vodMatches: (@Composable (FocusRequester, FocusRequester, Float) -> Unit)? = null,
    addonsManageable: Boolean = true, addonsProfileChangesAvailable: Boolean = addonsManageable, addonsLoaded: Boolean = true, retryAddons: () -> Unit = {},
    addonTarget: String? = null, configurableAddons: Set<String> = emptySet(), configureAddon: (String) -> Unit = {},
    addonConfigure: AddonConfigureRequest? = null, dismissAddonConfigure: () -> Unit = {}, removeAddon: (String) -> Unit = {},
    reorderAddons: ((List<String>) -> Unit)? = null, addonLogos: Map<String, String> = emptyMap(), sectionShown: (String) -> Unit = {},
    addonTracking: Map<String, AddonTrackingStatus> = emptyMap(),
    previewAddon: (suspend (String) -> AddonInstallPreview?)? = null,
    installWithConsent: ((String, AddonInstallConsent?, (Boolean) -> Unit) -> Unit)? = null,
    setTrackingConsent: ((String, Boolean?, Boolean?) -> Unit)? = null, retryTrackingConsent: ((String) -> Unit)? = null,
    changeServer: (() -> Unit)? = null) =
    TvSettingsScreen(local, addons, enabled, busy, error, notice, install, toggle, profiles, leave, profile, initialSection, prefs,
        change, account, initialLeave, sourceIntegrations, gateways, parental, accountRequested, adminSettingsRequested, accountDashboard,
        accountAccessRequested, gatewaysRequested, dashboardAddress, preferencesError, retryPreferences, installWithCompletion,
        devicePlayback, profilePage, profileTitles, tvDevices, vodMatches, addonsManageable, addonsProfileChangesAvailable, addonsLoaded, retryAddons,
        addonTarget, configurableAddons, configureAddon, addonConfigure, dismissAddonConfigure, removeAddon, reorderAddons, addonLogos,
        sectionShown, addonTracking, previewAddon, installWithConsent, setTrackingConsent, retryTrackingConsent, changeServer,
        addonInfo, placeholderQr)

@Composable
internal fun TvAddonSettingsFixture(addons: List<IntegrationConnection>, enabled: Set<String>, local: Boolean, busy: Boolean,
    scale: Float, initial: FocusRequester, sidebar: FocusRequester, info: Map<String, TvAddonInfo>, toggle: (String, Boolean) -> Unit,
    install: () -> Unit, placeholderQr: Boolean = false, loaded: Boolean = true, error: String? = null, retry: () -> Unit = {}, manage: Boolean = true,
    logos: Map<String, String> = emptyMap(), initialAddonId: String? = null, configurableAddons: Set<String> = emptySet(),
    configure: (String) -> Unit = {}, addonConfigure: AddonConfigureRequest? = null, dismissConfigure: () -> Unit = {},
    remove: (String) -> Unit = {}, profileChanges: Boolean = manage, reorder: ((List<String>) -> Unit)? = null,
    addonTracking: Map<String, AddonTrackingStatus> = emptyMap(),
    setTrackingConsent: ((String, Boolean?, Boolean?) -> Unit)? = null, retryTrackingConsent: ((String) -> Unit)? = null) =
    TvAddonSettings(addons, enabled, local, busy, scale, initial, sidebar, info, toggle, install, placeholderQr, loaded, error, retry, manage,
        logos, initialAddonId, configurableAddons, configure, addonConfigure, dismissConfigure, remove, profileChanges, reorder,
        addonTracking, setTrackingConsent, retryTrackingConsent)

@Composable
internal fun AddonSettingsFixture(local: Boolean, addons: List<IntegrationConnection>, enabledAddonIds: Set<String>, busy: Boolean,
    error: String?, sessionNotice: String?, install: (String) -> Unit, toggle: (String, Boolean) -> Unit, remove: (String) -> Unit,
    back: (() -> Unit)? = null, managementAvailable: Boolean = true,
    installWithCompletion: ((String, (Boolean) -> Unit) -> Unit)? = null, logos: Map<String, String> = emptyMap(),
    initialAddonId: String? = null, configurableAddons: Set<String> = emptySet(), configure: (String) -> Unit = {},
    configureFailure: Pair<String, String>? = null, retryConfigure: () -> Unit = {},
    profileChangesAvailable: Boolean = managementAvailable, inventoryLoaded: Boolean = true, retryInventory: () -> Unit = {},
    reorder: ((List<String>) -> Unit)? = null, addonTracking: Map<String, AddonTrackingStatus> = emptyMap(),
    previewAddon: (suspend (String) -> AddonInstallPreview?)? = null,
    installWithConsent: ((String, AddonInstallConsent?, (Boolean) -> Unit) -> Unit)? = null,
    setTrackingConsent: ((String, Boolean?, Boolean?) -> Unit)? = null, retryTrackingConsent: ((String) -> Unit)? = null,
    profileId: String? = null, useDetailsSheet: Boolean? = null) =
    AddonSettings(local, addons, enabledAddonIds, busy, error, sessionNotice, install, toggle, remove, back, managementAvailable,
        installWithCompletion, logos, initialAddonId, configurableAddons, configure, configureFailure, retryConfigure,
        profileChangesAvailable, inventoryLoaded, retryInventory, reorder, addonTracking, previewAddon, installWithConsent, setTrackingConsent,
        retryTrackingConsent, profileId, useDetailsSheet)

@Composable
internal fun PhoneSettingsFixture(profile: Profile?, addonCount: Int, local: Boolean, notice: String?,
    profiles: () -> Unit, addons: () -> Unit, leave: () -> Unit, back: () -> Unit, account: (() -> Unit)? = null,
    devices: (() -> Unit)? = null, stremioImport: (() -> Unit)? = null, preferences: ((String) -> Unit)? = null,
    parental: (() -> Unit)? = null, information: ((String) -> Unit)? = null, addDevice: (() -> Unit)? = null,
    householdPin: (() -> Unit)? = null, sourceIntegrations: (() -> Unit)? = null, deleteAccount: (() -> Unit)? = null,
    profilePage: (() -> Unit)? = null, gateways: (() -> Unit)? = null, vodMatches: (() -> Unit)? = null, downloads: (() -> Unit)? = null,
    watchOnTv: Boolean = false, watchOnTvValue: String = "Off", openWatchOnTv: (() -> Unit)? = null,
    listState: LazyListState = rememberPageListState(), accountNote: String? = null, display: (() -> Unit)? = null,
    changeServer: (() -> Unit)? = null) =
    PhoneSettings(profile, addonCount, local, notice, profiles, addons, leave, back, account, devices, stremioImport, preferences,
        parental, information, addDevice, householdPin, sourceIntegrations, deleteAccount, profilePage, gateways, vodMatches, downloads,
        watchOnTv, watchOnTvValue, openWatchOnTv, listState, accountNote, display, changeServer)
