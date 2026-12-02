package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.viptv.app.connection.autoQualityLabel
import org.viptv.app.connection.deviceMaxVideoHeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.state.preferenceTarget
import org.viptv.app.theme.Palette
import org.viptv.app.features.player.stillWatchingChoices
import org.viptv.app.features.player.stillWatchingLabel

@Composable
internal fun TvPlaybackSettings(name: String?, prefs: TvSettingsPreferences, scale: Float, initial: FocusRequester,
    sidebar: FocusRequester, change: (TvSettingsPreferences, String) -> Unit, choose: (String, List<String>, String?, (String) -> Unit) -> Unit,
    actualPreferencesOnly: Boolean = false, devicePlayback: DevicePlaybackState? = null, profileId: String? = null) {
    val sourceMemory = remember { org.viptv.app.state.SourceMemory.book() }
    val rows = tvPlaybackRows(actualPreferencesOnly, deviceRows = devicePlayback != null)
    val deviceHeight = remember { deviceMaxVideoHeight() }
    val mutations = LocalPendingMutation.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        TvSettingsHeading("Playback", scale, "These apply to ${name ?: "this profile"}’s profile.")
        rows.forEachIndexed { index, row ->
            val requester = if (index == 0) initial else null
            when (row) {
                nextEpisodeButtonRow -> TvSettingsRow(nextEpisodeButtonRow, nextEpisodeButtonDescription, scale, checked = prefs.nextEpisode,
                    requester = requester, left = sidebar, pending = mutations.isPending(preferenceTarget(row))) { change(prefs.copy(nextEpisode = !prefs.nextEpisode), row) }
                autoplayNextRow -> devicePlayback?.let { device ->
                    TvSettingsRow(row, autoplayNextDescription, scale, checked = device.value.autoplayNext, requester = requester, left = sidebar) {
                        device.setAutoplayNext(!device.value.autoplayNext) }
                }
                stillWatchingRow -> devicePlayback?.let { device ->
                    TvSettingsRow(row, stillWatchingDescription, scale, value = stillWatchingLabel(device.value.stillWatchingEpisodes), requester = requester, left = sidebar) {
                        choose(row, stillWatchingChoices.map { it.second }, stillWatchingLabel(device.value.stillWatchingEpisodes)) { label ->
                            stillWatchingChoices.firstOrNull { it.second == label }?.let { device.setStillWatchingEpisodes(it.first) } } }
                }
                skipIntrosRow -> TvSettingsRow(skipIntrosRow, skipIntrosDescription, scale, checked = prefs.skipIntros,
                    requester = requester, left = sidebar, pending = mutations.isPending(preferenceTarget(row))) { change(prefs.copy(skipIntros = !prefs.skipIntros), row) }
                skipCreditsRow -> TvSettingsRow(skipCreditsRow, skipCreditsDescription, scale, checked = prefs.skipCredits,
                    requester = requester, left = sidebar, pending = mutations.isPending(preferenceTarget(row))) { change(prefs.copy(skipCredits = !prefs.skipCredits), row) }
                rememberedSourceRow -> TvSettingsRow(rememberedSourceRow, rememberedSourceDescription, scale, checked = prefs.rememberSource,
                    requester = requester, left = sidebar, pending = mutations.isPending(preferenceTarget(row))) { change(prefs.copy(rememberSource = !prefs.rememberSource), row) }
                crossTitleSourceRow -> profileId?.let { profile ->
                    TvSettingsRow(row, crossTitleSourceDescription, scale, checked = sourceMemory.across(profile), requester = requester, left = sidebar) {
                        sourceMemory.setAcross(profile, !sourceMemory.across(profile)) }
                }
                "Default source" -> TvSettingsRow(row, scale = scale, value = prefs.source, pending = mutations.isPending(preferenceTarget(row)),
                    requester = requester, left = sidebar) {
                    choose(row, listOf("Best match", "Always ask"), prefs.source) { change(prefs.copy(source = it), row) } }
                "Preferred quality" -> TvSettingsRow(row, scale = scale,
                    value = tvQualityLabel(prefs.quality, deviceHeight), requester = requester, left = sidebar,
                    pending = mutations.isPending(preferenceTarget(row))) {
                    choose(row, listOf("Auto", "4K", "1080p", "720p"), tvQualityChoice(prefs.quality)) { change(prefs.copy(quality = it), row) } }
                "HDR and Dolby Vision" -> TvSettingsRow(row, scale = scale, value = prefs.hdr, pending = mutations.isPending(preferenceTarget(row)),
                    requester = requester, left = sidebar) {
                    choose(row, hdrPreferenceChoices.map { it.second }, prefs.hdr) { change(prefs.copy(hdr = it), row) } }
                "Match frame rate" -> TvSettingsRow(row, "Switches the TV to the video’s frame rate for smoother motion", scale, checked = prefs.frameRate,
                    requester = requester, left = sidebar, pending = mutations.isPending(preferenceTarget(row))) { change(prefs.copy(frameRate = !prefs.frameRate), row) }
            }
        }
    }
}

internal fun tvQualityLabel(quality: String, deviceHeight: Int?): String =
    if (quality == "Auto" || quality == "Best available") autoQualityLabel(deviceHeight) else quality
