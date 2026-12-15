package org.viptv.app.features.settings

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*

internal enum class SettingsGroup(val label: String) {
    Profile("Profile"),
    Playback("Playback"),
    Account("Account"),
    ThisDevice("This device"),
    AboutHelp("About & Help");

    val rows: List<SettingsRow> get() = SettingsRow.entries.filter { it.group == this }
}

internal enum class SettingsRow(val group: SettingsGroup, val key: String, val label: String, val icon: ImageVector) {
    Profile(SettingsGroup.Profile, "Profile", "Profile", Lucide.UserRound),
    LinkedServices(SettingsGroup.Profile, "Linked services", "Linked services", Lucide.Link),
    ParentalControls(SettingsGroup.Profile, "Parental controls", "Parental controls", Lucide.LockKeyhole),
    ImportFromStremio(SettingsGroup.Profile, stremioImportSection, "Import from Stremio", Lucide.Import),

    Playback(SettingsGroup.Playback, "Playback", "Playback", Lucide.CirclePlay),
    SubtitlesAudio(SettingsGroup.Playback, "Subtitles & audio", "Subtitles & audio", Lucide.Captions),

    Account(SettingsGroup.Account, "Account", "Account", Lucide.UserRound),
    Password(SettingsGroup.Account, "Password", "Password", Lucide.KeyRound),
    Passkeys(SettingsGroup.Account, passkeysSection, passkeysSection, Lucide.FingerprintPattern),
    HouseholdPin(SettingsGroup.Account, "Household PIN", "Household PIN", Lucide.Lock),
    Devices(SettingsGroup.Account, "Devices", "Devices & sessions", Lucide.Monitor),
    AddDevice(SettingsGroup.Account, "Add a device", "Add a device", Lucide.Smartphone),
    Addons(SettingsGroup.Account, "Add-ons", "Add-ons", Lucide.Puzzle),
    SourceIntegrations(SettingsGroup.Account, "Source integrations", "Source integrations", Lucide.Server),
    VodMatches(SettingsGroup.Account, "VOD matches", "VOD matches", Lucide.Merge),
    Gateways(SettingsGroup.Account, "Gateways", "Playback gateways", Lucide.Network),
    SignOut(SettingsGroup.Account, "Sign out", "Sign out", Lucide.LogOut),
    DeleteAccount(SettingsGroup.Account, "Delete account", "Delete account", Lucide.Trash2),

    Display(SettingsGroup.ThisDevice, "Display", "Display", Lucide.Monitor),
    Downloads(SettingsGroup.ThisDevice, downloadsSection, downloadsSection, Lucide.Download),
    WatchOnTv(SettingsGroup.ThisDevice, "Watch on TV", "Watch on TV", org.viptv.app.features.remote.RemoteGlyph),

    About(SettingsGroup.AboutHelp, "About", "About", Lucide.Info),
    Help(SettingsGroup.AboutHelp, "Help", "Help", Lucide.Info);

    val dangerous: Boolean get() = this == SignOut || this == DeleteAccount
}

internal data class SettingsSection(val group: SettingsGroup, val rows: List<SettingsRow>) {
    val key: String get() = "group:${group.name}"
}

internal fun settingsSections(available: Set<SettingsRow>): List<SettingsSection> =
    SettingsGroup.entries.mapNotNull { group ->
        group.rows.filter { it in available }.takeIf { it.isNotEmpty() }?.let { SettingsSection(group, it) }
    }

internal fun availableRows(parental: Boolean, stremioImport: Boolean, playback: Boolean, account: Boolean,
    devices: Boolean, addDevice: Boolean, information: Boolean,
    householdPin: Boolean = false, sourceIntegrations: Boolean = false, deleteAccount: Boolean = false,
    linkedServices: Boolean = false, password: Boolean = false, passkeys: Boolean = false,
    vodMatches: Boolean = false, gateways: Boolean = false, watchOnTv: Boolean = false, downloads: Boolean = false): Set<SettingsRow> = buildSet {
    add(SettingsRow.Profile)
    if (linkedServices) add(SettingsRow.LinkedServices)
    if (parental) add(SettingsRow.ParentalControls)
    if (stremioImport) add(SettingsRow.ImportFromStremio)
    if (playback) { add(SettingsRow.Playback); add(SettingsRow.SubtitlesAudio) }
    if (watchOnTv) add(SettingsRow.WatchOnTv)
    if (downloads) add(SettingsRow.Downloads)
    if (information) { add(SettingsRow.About); add(SettingsRow.Help) }
    if (account) add(SettingsRow.Account)
    if (password) add(SettingsRow.Password)
    if (passkeys) add(SettingsRow.Passkeys)
    if (householdPin) add(SettingsRow.HouseholdPin)
    if (devices) add(SettingsRow.Devices)
    if (addDevice) add(SettingsRow.AddDevice)
    add(SettingsRow.Addons)
    if (sourceIntegrations) add(SettingsRow.SourceIntegrations)
    if (vodMatches) add(SettingsRow.VodMatches)
    if (gateways) add(SettingsRow.Gateways)
    add(SettingsRow.SignOut)
    if (deleteAccount) add(SettingsRow.DeleteAccount)
}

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
