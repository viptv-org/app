package org.viptv.app.features.settings

import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.connection.Profile
import org.viptv.app.features.entry.ProfileAvatar
import org.viptv.app.theme.Palette
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.BackControl
import org.viptv.app.components.IconButton

@Composable
internal fun PhoneSettings(profile: Profile?, addonCount: Int, local: Boolean, notice: String?,
    profiles: () -> Unit, addons: () -> Unit, leave: () -> Unit, back: () -> Unit, account: (() -> Unit)? = null, devices: (() -> Unit)? = null, stremioImport: (() -> Unit)? = null, preferences: ((String) -> Unit)? = null, parental: (() -> Unit)? = null, information: ((String) -> Unit)? = null, addDevice: (() -> Unit)? = null,
    householdPin: (() -> Unit)? = null, sourceIntegrations: (() -> Unit)? = null, deleteAccount: (() -> Unit)? = null,
    profilePage: (() -> Unit)? = null, gateways: (() -> Unit)? = null,
    vodMatches: (() -> Unit)? = null, downloads: (() -> Unit)? = null, watchOnTv: Boolean = false, watchOnTvValue: String = "Off", openWatchOnTv: (() -> Unit)? = null,
    listState: LazyListState = rememberPageListState(), accountNote: String? = null, display: (() -> Unit)? = null,
    changeServer: (() -> Unit)? = null) {
    val available = availableRows(parental != null, stremioImport != null, preferences != null, account != null,
        devices != null, addDevice != null, information = information != null,
        householdPin = householdPin != null, sourceIntegrations = sourceIntegrations != null,
        deleteAccount = deleteAccount != null,
        gateways = gateways != null, vodMatches = vodMatches != null,
        watchOnTv = watchOnTv, downloads = downloads != null, changeServer = changeServer != null)
    val accentName = accentChoice((LocalTvDisplayState.current ?: rememberTvDisplayState()).value).name
    val open: (SettingsRow) -> Unit = { row ->
        when (row) {
            SettingsRow.Profile -> profilePage?.invoke()
            SettingsRow.ParentalControls -> parental?.invoke()
            SettingsRow.ImportFromStremio -> stremioImport?.invoke()
            SettingsRow.Playback, SettingsRow.SubtitlesAudio -> preferences?.invoke(row.key)
            SettingsRow.About, SettingsRow.Help -> information?.invoke(row.key)
            SettingsRow.Account -> account?.invoke()
            SettingsRow.HouseholdPin -> householdPin?.invoke()
            SettingsRow.Devices -> devices?.invoke()
            SettingsRow.AddDevice -> addDevice?.invoke()
            SettingsRow.Addons -> addons()
            SettingsRow.SourceIntegrations -> sourceIntegrations?.invoke()
            SettingsRow.VodMatches -> vodMatches?.invoke()
            SettingsRow.Gateways -> gateways?.invoke()
            SettingsRow.WatchOnTv -> openWatchOnTv?.invoke()
            SettingsRow.Downloads -> downloads?.invoke()
            SettingsRow.Display -> display?.invoke()
            SettingsRow.ChangeServer -> changeServer?.invoke()
            SettingsRow.SignOut -> leave()
            SettingsRow.DeleteAccount -> deleteAccount?.invoke()
            else -> Unit
        }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp)) {
            BackControl(back, Modifier.align(Alignment.CenterStart))
            Text("Settings", Modifier.align(Alignment.Center), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        LazyColumn(Modifier.weight(1f), listState, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
            item {
                Spacer(Modifier.height(18.dp))
                Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
                    Row(Modifier.fillMaxWidth().pointerClickable(onClick = profiles).padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        ProfileAvatar(profile, 56.dp, 12.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(profile?.name ?: "Profile", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Text("Switch profile", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Palette.secondary)
                        }
                        Icon(Lucide.ChevronRight, null, Modifier.size(20.dp), tint = Palette.tertiary)
                    }
                }
            }
            notice?.let { item { Text(it, Modifier.padding(top = 18.dp), color = Palette.danger) } }
            settingsSections(available).forEach { section ->
                item(key = section.key) {
                    Column {
                        SettingsGroupLabel(section.group.label, SettingsLayout.Phone)
                        Surface(shape = RoundedCornerShape(14.dp), color = Palette.surface) {
                            Column {
                                section.rows.forEachIndexed { index, row ->
                                    if (index > 0) SettingsDivider()
                                    val label = if (row == SettingsRow.SignOut) signOutLabel(local) else row.label
                                    if (row.dangerous) SettingsDangerItem(label, row.icon) { open(row) }
                                    else SettingsItem(label, row.icon, subtitle = if (row == SettingsRow.Account && accountNote != null) accountNote else row.subtitle(addonCount, local),
                                        value = when (row) { SettingsRow.WatchOnTv -> watchOnTvValue; SettingsRow.Display -> accentName; else -> null }, action = { open(row) })
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

private fun SettingsRow.subtitle(addonCount: Int, local: Boolean): String? = when (this) {
    SettingsRow.Account -> if (local) "Using this device locally" else "Connected to a server"
    SettingsRow.Addons -> "$addonCount installed"
    SettingsRow.WatchOnTv -> watchOnTvSubtitle
    else -> null
}

@Composable
private fun SettingsDivider() { HorizontalDivider(color = Palette.raised, thickness = 1.dp) }
