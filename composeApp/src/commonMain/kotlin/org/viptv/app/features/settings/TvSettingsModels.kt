package org.viptv.app.features.settings

import androidx.compose.ui.graphics.vector.ImageVector
import com.composables.icons.lucide.*
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.state.CHANGE_SERVER

internal enum class TvSettingsSection(val label: String, val group: SettingsGroup, val icon: ImageVector, val scope: SettingsScope) {
    Profile("Profile", SettingsGroup.Profile, Lucide.UserRound, SettingsScope.Device),
    SwitchProfile("Switch profile", SettingsGroup.Profile, Lucide.Users, SettingsScope.Device),
    Parental("Parental controls", SettingsGroup.Profile, Lucide.LockKeyhole, SettingsScope.Device),
    Playback("Playback", SettingsGroup.Playback, Lucide.CirclePlay, SettingsScope.Device),
    Subtitles("Subtitles & audio", SettingsGroup.Playback, Lucide.Captions, SettingsScope.Device),
    Account("Account", SettingsGroup.Account, Lucide.UserRound, SettingsScope.Device),
    Addons("Add-ons", SettingsGroup.Account, Lucide.Puzzle, SettingsScope.Device),
    Sources("Source integrations", SettingsGroup.Account, Lucide.Server, SettingsScope.Device),
    VodMatches("VOD matches", SettingsGroup.Account, Lucide.Merge, SettingsScope.Server),
    Gateways("Playback gateways", SettingsGroup.Account, Lucide.Network, SettingsScope.Server),
    ChangeServer(CHANGE_SERVER, SettingsGroup.Account, Lucide.ArrowLeftRight, SettingsScope.Server),
    SignOut("Sign out", SettingsGroup.Account, Lucide.LogOut, SettingsScope.Device),
    Display("Display", SettingsGroup.ThisDevice, Lucide.Monitor, SettingsScope.Device),
    About("About", SettingsGroup.AboutHelp, Lucide.Info, SettingsScope.Device);

    val leavesSettings: Boolean get() = this == SwitchProfile || this == ChangeServer || this == SignOut
    val dangerous: Boolean get() = this == SignOut

    /** Draws a failure beside what failed, so the page puts no line of its own under it. */
    val drawsFailure: Boolean get() = this == Profile || this == Account

    fun label(local: Boolean): String = if (this == SignOut) signOutLabel(local) else label
}

internal fun tvSettingsGroups(changeServer: Boolean = false, localMode: Boolean = false): List<Pair<SettingsGroup, List<TvSettingsSection>>> =
    SettingsGroup.entries.mapNotNull { group ->
        TvSettingsSection.entries.filter { it.group == group && (changeServer || it != TvSettingsSection.ChangeServer) && it.scope.listed(localMode) }
            .takeIf { it.isNotEmpty() }?.let { group to it }
    }

internal fun listedTvSection(label: String?, localMode: Boolean): TvSettingsSection {
    val listed = tvSettingsGroups(changeServer = true, localMode = localMode).flatMap { it.second }
    return listed.firstOrNull { it.label == label && !it.leavesSettings } ?: listed.firstOrNull { it == TvSettingsSection.Playback } ?: listed.first()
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
    /** Only its five subtitle style keys count. */
    val subtitleStyle: ProfilePreferences = ProfilePreferences(),
)
internal data class TvAddonInfo(val subtitle: String, val color: Long, val letter: String? = null)
