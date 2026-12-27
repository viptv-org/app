package org.viptv.app.features.settings

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.state.CHANGE_SERVER

internal enum class SettingsGroup(val label: String) {
    Profile("Profile"),
    Playback("Playback"),
    Account("Account"),
    ThisDevice("This device"),
    AboutHelp("About & Help");

    val rows: List<SettingsRow> get() = SettingsRow.entries.filter { it.group == this }
}

internal enum class SettingsScope { Device, Server }

// Without an account, Settings lists only the pages that do something on this device.
internal fun SettingsScope.listed(localMode: Boolean): Boolean = !localMode || this == SettingsScope.Device

internal enum class SettingsRow(val group: SettingsGroup, val key: String, val label: String, val icon: ImageVector, val scope: SettingsScope) {
    Profile(SettingsGroup.Profile, "Profile", "Profile", Lucide.UserRound, SettingsScope.Device),
    ParentalControls(SettingsGroup.Profile, "Parental controls", "Parental controls", Lucide.LockKeyhole, SettingsScope.Device),
    ImportFromStremio(SettingsGroup.Profile, stremioImportSection, "Import from Stremio", Lucide.Import, SettingsScope.Server),

    Playback(SettingsGroup.Playback, "Playback", "Playback", Lucide.CirclePlay, SettingsScope.Device),
    SubtitlesAudio(SettingsGroup.Playback, "Subtitles & audio", "Subtitles & audio", Lucide.Captions, SettingsScope.Device),

    Account(SettingsGroup.Account, "Account", "Account & security", Lucide.UserRound, SettingsScope.Server),
    HouseholdPin(SettingsGroup.Account, "Household PIN", "Household PIN", Lucide.Lock, SettingsScope.Server),
    Devices(SettingsGroup.Account, "Devices", "Devices & sessions", Lucide.Monitor, SettingsScope.Server),
    AddDevice(SettingsGroup.Account, "Add a device", "Add a device", Lucide.Smartphone, SettingsScope.Server),
    Addons(SettingsGroup.Account, "Add-ons", "Add-ons", Lucide.Puzzle, SettingsScope.Device),
    SourceIntegrations(SettingsGroup.Account, "Source integrations", "Source integrations", Lucide.Server, SettingsScope.Device),
    VodMatches(SettingsGroup.Account, "VOD matches", "VOD matches", Lucide.Merge, SettingsScope.Server),
    Gateways(SettingsGroup.Account, "Gateways", "Playback gateways", Lucide.Network, SettingsScope.Server),
    ChangeServer(SettingsGroup.Account, CHANGE_SERVER, CHANGE_SERVER, Lucide.ArrowLeftRight, SettingsScope.Server),
    SignOut(SettingsGroup.Account, "Sign out", "Sign out", Lucide.LogOut, SettingsScope.Device),
    DeleteAccount(SettingsGroup.Account, "Delete account", "Delete account", Lucide.Trash2, SettingsScope.Server),

    Display(SettingsGroup.ThisDevice, "Display", "Display", Lucide.Monitor, SettingsScope.Device),
    Downloads(SettingsGroup.ThisDevice, downloadsSection, downloadsSection, Lucide.Download, SettingsScope.Device),
    WatchOnTv(SettingsGroup.ThisDevice, "Watch on TV", "Watch on TV", org.viptv.app.features.remote.RemoteGlyph, SettingsScope.Device),

    About(SettingsGroup.AboutHelp, "About", "About", Lucide.Info, SettingsScope.Device),
    Help(SettingsGroup.AboutHelp, "Help", "Help", Lucide.Info, SettingsScope.Device);

    val dangerous: Boolean get() = this == SignOut || this == DeleteAccount
    val opensPage: Boolean get() = !dangerous && this != ChangeServer
}

internal data class SettingsSection(val group: SettingsGroup, val rows: List<SettingsRow>) {
    val key: String get() = "group:${group.name}"
}

internal fun settingsSections(available: Set<SettingsRow>): List<SettingsSection> =
    SettingsGroup.entries.mapNotNull { group ->
        group.rows.filter { it in available }.takeIf { it.isNotEmpty() }?.let { SettingsSection(group, it) }
    }

internal fun availableRows(parental: Boolean, stremioImport: Boolean, playback: Boolean, account: Boolean,
    devices: Boolean, addDevice: Boolean, information: Boolean, localMode: Boolean,
    householdPin: Boolean = false, sourceIntegrations: Boolean = false, deleteAccount: Boolean = false,
    vodMatches: Boolean = false, gateways: Boolean = false, watchOnTv: Boolean = false, downloads: Boolean = false,
    changeServer: Boolean = false): Set<SettingsRow> = buildSet {
    add(SettingsRow.Profile)
    if (parental) add(SettingsRow.ParentalControls)
    if (stremioImport) add(SettingsRow.ImportFromStremio)
    if (playback) { add(SettingsRow.Playback); add(SettingsRow.SubtitlesAudio) }
    add(SettingsRow.Display)
    if (watchOnTv) add(SettingsRow.WatchOnTv)
    if (downloads) add(SettingsRow.Downloads)
    if (information) { add(SettingsRow.About); add(SettingsRow.Help) }
    if (account) add(SettingsRow.Account)
    if (householdPin) add(SettingsRow.HouseholdPin)
    if (devices) add(SettingsRow.Devices)
    if (addDevice) add(SettingsRow.AddDevice)
    add(SettingsRow.Addons)
    if (sourceIntegrations) add(SettingsRow.SourceIntegrations)
    if (vodMatches) add(SettingsRow.VodMatches)
    if (gateways) add(SettingsRow.Gateways)
    if (changeServer) add(SettingsRow.ChangeServer)
    add(SettingsRow.SignOut)
    if (deleteAccount) add(SettingsRow.DeleteAccount)
}.filterTo(mutableSetOf()) { it.scope.listed(localMode) }

internal const val downloadsSection = "Downloads"
internal const val passkeysSection = "Passkeys"

internal const val changeConnectionTitle = "Change connection?"

internal const val changeConnectionAction = "Change connection"

internal fun changeConnectionBody(television: Boolean) =
    "Your local library and progress stay on ${if (television) "this TV" else "this device"}. You'll choose a server or local mode next."

internal fun signOutLabel(local: Boolean) = if (local) changeConnectionAction else "Sign out"

internal enum class SettingsLayout(val groupLabelSize: TextUnit, val groupLabelTracking: Float,
    val groupLabelHorizontal: Dp, val groupLabelAbove: Dp, val groupLabelBelow: Dp) {
    Phone(11.sp, .08f, 16.dp, groupLabelAbove = 2.dp, groupLabelBelow = 8.dp),
    Tablet(11.sp, .08f, 16.dp, groupLabelAbove = 16.dp, groupLabelBelow = 12.dp),
    Desktop(12.sp, .06f, 12.dp, groupLabelAbove = 8.dp, groupLabelBelow = 8.dp),
    Web(12.sp, 0f, 0.dp, groupLabelAbove = 12.dp, groupLabelBelow = 12.dp),
}
