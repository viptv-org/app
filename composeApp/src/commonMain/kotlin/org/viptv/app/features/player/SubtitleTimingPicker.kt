package org.viptv.app.features.player

import org.viptv.app.player.AudioTimingUiState
import org.viptv.app.player.SubtitleSyncAvailability
import org.viptv.app.player.SubtitleSyncUiState
import org.viptv.app.player.offsetLabel

internal const val EXPERIMENTAL_SUBTITLE_SYNC = "Auto-sync is experimental."
internal const val TIMING_FAILURE = "Couldn't apply timing. Try again."

internal fun subtitleTimingStatus(ui: SubtitleSyncUiState): String = when {
    ui.failed -> TIMING_FAILURE
    ui.applying -> "Applying timing…"
    ui.manual -> "Manual ${offsetLabel(ui.appliedUs)}"
    ui.availability == SubtitleSyncAvailability.Failed ||
        ui.availability == SubtitleSyncAvailability.RetainedAudioUnavailable -> "Automatic timing unavailable"
    ui.automatic && ui.availability == SubtitleSyncAvailability.Ambiguous -> "Couldn’t find a reliable match"
    ui.automatic && ui.availability == SubtitleSyncAvailability.Unavailable -> "Automatic timing unavailable"
    ui.automatic && ui.availability == SubtitleSyncAvailability.Observing -> "Checking sync…"
    ui.corrected -> if (ui.appliedUs == 0L) "Already in sync" else "Synced ${offsetLabel(ui.appliedUs)}"
    !ui.automatic -> "Original timing"
    else -> "Checking sync…"
}

internal fun automaticTimingReason(ui: SubtitleSyncUiState): String? = when {
    ui.availability == SubtitleSyncAvailability.Failed -> "Couldn’t check timing. Try again."
    !ui.trackCanBeAnalysed && (!ui.providerSelected || ui.localAudioAvailable) -> "Auto-sync isn’t available for these subtitles."
    !ui.localAudioAvailable || ui.availability == SubtitleSyncAvailability.RetainedAudioUnavailable ->
        "Can’t check timing with this audio. Adjust it manually."
    else -> null
}

internal fun audioTimingStatus(ui: AudioTimingUiState): String = when {
    ui.failed -> TIMING_FAILURE
    ui.applying -> "Applying timing…"
    else -> "Manual ${offsetLabel(ui.appliedUs)}"
}
