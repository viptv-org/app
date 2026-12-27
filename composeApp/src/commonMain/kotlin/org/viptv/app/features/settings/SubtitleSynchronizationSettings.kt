package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.features.player.*
import org.viptv.app.player.AudioTimingUiState
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.SubtitleSyncUiState
import org.viptv.app.theme.Palette

internal class SubtitleTimingSettings(
    val input: PlaybackInput? = null,
    val automatic: Boolean? = null,
    val changeAutomatic: (Boolean) -> Unit = {},
    val adjust: (SyncKind) -> Unit = {},
)

internal val LocalSubtitleTimingSettings = compositionLocalOf { SubtitleTimingSettings() }

@Composable
internal fun SubtitleSettingsHeading(label: String, scale: Float = 1f, television: Boolean = false) {
    Text(label, Modifier.semantics { heading() }, color = Palette.text, fontWeight = FontWeight.SemiBold,
        fontSize = (if (television) 24 * scale else 18f).sp, lineHeight = (if (television) 30 * scale else 24f).sp)
}

@Composable
internal fun SubtitleSynchronizationSettings(scale: Float = 1f, sidebar: FocusRequester? = null) {
    val settings = LocalSubtitleTimingSettings.current
    val input = settings.input
    val subtitle = input?.subtitleSync?.ui?.collectAsState()?.value ?: SubtitleSyncUiState()
    val audio = input?.offsets?.audioUi?.collectAsState()?.value ?: AudioTimingUiState()
    val support = input?.offsets?.supported?.collectAsState()?.value
    val selectedSubtitle = input?.lastTimingTracks?.subtitles?.any { it.selected } == true
    val active = input != null
    val checked = if (subtitle.qualified) settings.automatic != false else subtitle.automatic
    val canToggle = subtitle.qualified || subtitle.automatic
    val available = subtitle.localAudioAvailable && subtitle.trackCanBeAnalysed
    val tv = sidebar != null
    var choice by remember { mutableStateOf(false) }
    @Composable fun Note(text: String) = Text(text, color = Palette.secondary, fontSize = (if (tv) 20 * scale else 14f).sp,
        lineHeight = (if (tv) 26 * scale else 20f).sp)
    @Composable fun Action(label: String, value: String, enabled: Boolean, run: () -> Unit) {
        when {
            sidebar == null -> PhonePreferenceRow(label, value, enabled, choose = run)
            enabled -> TvSettingsRow(label, scale = scale, value = value, left = sidebar, rowHeight = 72, activate = run)
            else -> TvSettingsActionsRow(label, subtitle = null, scale = scale, rowHeight = 72) {
                Text(value, color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp,
                    fontWeight = FontWeight.Medium)
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy((if (tv) 10 * scale else 8f).dp)) {
        SubtitleSettingsHeading("Synchronization", scale, tv)
        Note("Adjusts matching subtitles while you watch. Manual changes take priority.")
        Action("Automatic subtitle timing", if (checked) "On" else "Off", canToggle) { choice = true }
        when {
            !active -> Note("Open a video to adjust timing.")
            !subtitle.qualified && available -> Note(EXPERIMENTAL_SUBTITLE_SYNC)
            !available -> {
                Note("Automatic timing unavailable")
                automaticTimingReason(subtitle)?.let { Note(it) }
            }
        }
        if (active) {
            val subtitleReason = if (!selectedSubtitle) SUBTITLES_OFF else if (support?.subtitles != true) "Subtitle timing unavailable for this track" else null
            Action("Subtitle sync", subtitleReason ?: subtitleTimingStatus(subtitle), subtitleReason == null) { settings.adjust(SyncKind.Subtitle) }
            val audioReason = "Audio timing unavailable here".takeUnless { support?.audio == true }
            Action("Audio sync", audioReason ?: audioTimingStatus(audio), audioReason == null) { settings.adjust(SyncKind.Audio) }
        }
    }
    if (choice) {
        val selected = if (checked) "On" else "Off"
        val options = if (subtitle.qualified) listOf("On", "Off") else listOf("Off")
        fun choose(value: String) { settings.changeAutomatic(value == "On"); choice = false }
        if (tv) TvSettingsChoiceDialog(TvSettingsChoice("Automatic subtitle timing", options, selected, { choose(it) }), scale) { choice = false }
        else PhoneChoiceDialog("Automatic subtitle timing", options.map { it to it }, selected, { choose(it) }) { choice = false }
    }
}
