package org.viptv.app.features.settings

import androidx.compose.ui.graphics.vector.ImageVector
import com.composables.icons.lucide.*
import org.viptv.app.state.CHANGE_SERVER

internal enum class TvSettingsSection(val label: String, val group: SettingsGroup, val icon: ImageVector) {
    Profile("Profile", SettingsGroup.Profile, Lucide.UserRound),
    SwitchProfile("Switch profile", SettingsGroup.Profile, Lucide.Users),
    Parental("Parental controls", SettingsGroup.Profile, Lucide.LockKeyhole),
    Playback("Playback", SettingsGroup.Playback, Lucide.CirclePlay),
    Subtitles("Subtitles & audio", SettingsGroup.Playback, Lucide.Captions),
    Account("Account", SettingsGroup.Account, Lucide.UserRound),
    Addons("Add-ons", SettingsGroup.Account, Lucide.Puzzle),
    Sources("Source integrations", SettingsGroup.Account, Lucide.Server),
    VodMatches("VOD matches", SettingsGroup.Account, Lucide.Merge),
    Gateways("Playback gateways", SettingsGroup.Account, Lucide.Network),
    ChangeServer(CHANGE_SERVER, SettingsGroup.Account, Lucide.ArrowLeftRight),
    SignOut("Sign out", SettingsGroup.Account, Lucide.LogOut),
    Display("Display", SettingsGroup.ThisDevice, Lucide.Monitor),
    About("About", SettingsGroup.AboutHelp, Lucide.Info);

    val leavesSettings: Boolean get() = this == SwitchProfile || this == ChangeServer || this == SignOut
    val dangerous: Boolean get() = this == SignOut

    /** Draws a failure beside what failed, so the page puts no line of its own under it. */
    val drawsFailure: Boolean get() = this == Profile || this == Account

    fun label(local: Boolean): String = if (this == SignOut) signOutLabel(local) else label
}

internal fun tvSettingsGroups(changeServer: Boolean = false): List<Pair<SettingsGroup, List<TvSettingsSection>>> =
    SettingsGroup.entries.mapNotNull { group ->
        TvSettingsSection.entries.filter { it.group == group && (changeServer || it != TvSettingsSection.ChangeServer) }.takeIf { it.isNotEmpty() }?.let { group to it }
    }

internal data class TvSettingsPreferences(
    val nextEpisode: Boolean = true,
    val skipIntros: Boolean = true,
    val skipCredits: Boolean = true,
    val rememberSource: Boolean = true,
    val source: String = "Best match",
    val quality: String = "Auto",
    val hdr: String = "No preference",
    val frameRate: Boolean = true,
    val subtitleMode: String = "always",
    val subtitleLanguage: String = "English",
    val audioLanguage: String = "Original language",
    val subtitleSize: String = "Large",
    val subtitleBackground: String = "None",
    val subtitleColor: Long = 0xFFFFFFFF,
    val subtitleBackgroundColor: String = "#00000000",
)
internal data class TvAddonInfo(val subtitle: String, val color: Long, val letter: String? = null)
