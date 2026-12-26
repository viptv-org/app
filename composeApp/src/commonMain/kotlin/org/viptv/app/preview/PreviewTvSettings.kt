package org.viptv.app.preview

import androidx.compose.runtime.*
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.KidsPolicy
import org.viptv.app.connection.ParentAccess
import org.viptv.app.connection.ParentProfileControls
import org.viptv.app.connection.ProfileCapabilities
import org.viptv.app.connection.ProfileManagement
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.ServerProfile
import org.viptv.app.connection.SourceCredentialField
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.connection.SourceProviderChoice
import org.viptv.app.features.settings.*
import org.viptv.app.state.Screen
import org.viptv.engine.wire.*

@Composable
internal fun PreviewTvSettings(variant: String, go: (Screen) -> Unit) {
    var prefs by remember { mutableStateOf(TvSettingsPreferences(subtitleStyle = ProfilePreferences(subtitle_edge_style = "auto", subtitle_lift = 0))) }
    var enabled by remember { mutableStateOf(setOf("addon-a", "addon-b")) }
    val addons = remember { listOf(
        IntegrationConnection("addon-a", "stremio", "preview", null, "[Add-on A]", true, 1, listOf(Capability.METADATA, Capability.SOURCES)),
        IntegrationConnection("addon-b", "stremio", "preview", null, "[Add-on B]", true, 1, listOf(Capability.SOURCES)),
        IntegrationConnection("addon-c", "stremio", "preview", null, "[Add-on C]", true, 1, listOf(Capability.LIVETV))) }
    val info = remember { mapOf("addon-a" to TvAddonInfo("Movies and series · [1,240] titles", 0xFF3D6C88, "A"),
        "addon-b" to TvAddonInfo("Movies · [860] titles", 0xFF8151A0, "B"),
        "addon-c" to TvAddonInfo("Live channels · [312] channels", 0xFF4F9273, "C")) }
    val section = when (variant) { "Subs" -> TvSettingsSection.Subtitles; "Addons" -> TvSettingsSection.Addons;
        "Sources" -> TvSettingsSection.Sources; "Display" -> TvSettingsSection.Display;
        "About" -> TvSettingsSection.About; "Parental" -> TvSettingsSection.Parental;
        "SignOut", "Account" -> TvSettingsSection.Account; else -> TvSettingsSection.Playback }
    val parentalSnapshot = remember { ProfileManagement(
        listOf(ServerProfile("preview", "vynxc"), ServerProfile("zayne", "zayne", kids = true, max_age = 10)),
        ProfileCapabilities(FeatureAvailability("Available"), FeatureAvailability("Available"), FeatureAvailability("Available"),
            FeatureAvailability("Available"), FeatureAvailability("Unsupported"), FeatureAvailability("Available")),
        ParentAccess(true, true, false)) }
    val parentalControls = remember { mapOf("preview" to ParentProfileControls(KidsPolicy()), "zayne" to ParentProfileControls(KidsPolicy(true, 10))) }
    val sources = remember { SourceIntegrationSnapshot(listOf(
        SourceIntegrationSchema("viptv_sources", "VIPTV Sources", "Ready", runtime_enabled = true, connection_id = "viptv-sources",
            credential_fields = listOf(SourceCredentialField("tmdb_key", "TMDB key")), provider_choices = List(8) { SourceProviderChoice("p$it", "Provider $it") }),
        SourceIntegrationSchema("xtream", "Xtream live TV", "Needs configuration", runtime_enabled = true,
            credential_fields = listOf(SourceCredentialField("server", "Server"), SourceCredentialField("username", "Username"), SourceCredentialField("password", "Password"))),
        SourceIntegrationSchema("m3u", "M3U live TV", "Needs configuration"),
    )) }
    TvSettingsScreen(variant != "SignOut", addons, enabled, false, null, null, {}, { id, value -> enabled = if (value) enabled + id else enabled - id },
        { go(Screen.Profiles) }, { go(Screen.Connect) }, PreviewData.profile, initialSection = section, prefs = prefs,
        change = { next, _ -> prefs = next }, account = TvAccountInfo("vynxc", "vynxc", "owner", 3, allowNewAccounts = true),
        initialLeave = variant == "SignOut",
        sourceIntegrations = { first, sidebar, scale -> SourceIntegrationSettings(sources, true, false, null, false, null, null, {}, { _, _, _ -> }, {}, television = true, profileName = "vynxc", tvScale = scale, first = first, left = sidebar) },
        gateways = null,
        parental = { first, sidebar, scale -> TvParentControlsSettings(parentalSnapshot, parentalControls, false, null, null, 0, {}, {}, { _, _ -> }, { _, _ -> }, { _, _, _ -> }, {}, first, sidebar, scale) },
        accountRequested = null, adminSettingsRequested = null, accountDashboard = null, accountAccessRequested = null, gatewaysRequested = null,
        dashboardAddress = null, preferencesError = null, retryPreferences = null, installWithCompletion = null, devicePlayback = null,
        profilePage = null, profileTitles = null, tvDevices = null, vodMatches = null,
        addonsManageable = true, addonsProfileChangesAvailable = true, addonsLoaded = true, retryAddons = {}, addonTarget = null,
        configurableAddons = emptySet(), configureAddon = {}, addonConfigure = null, dismissAddonConfigure = {}, removeAddon = {},
        reorderAddons = null, addonLogos = emptyMap(), sectionShown = {}, addonTracking = emptyMap(), previewAddon = null,
        installWithConsent = null, setTrackingConsent = null, retryTrackingConsent = null, changeServer = null,
        addonInfo = info, placeholderQr = true)
}
